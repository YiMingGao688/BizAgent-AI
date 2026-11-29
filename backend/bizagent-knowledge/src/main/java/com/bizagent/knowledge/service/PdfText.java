package com.bizagent.knowledge.service;

import org.apache.pdfbox.Loader;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.pdf.PDFParser;
import org.apache.tika.parser.pdf.PDFParserConfig;
import org.apache.tika.parser.pdf.OcrConfig;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static com.bizagent.knowledge.api.KnowledgeQueries.REPLENISHMENT_POLICY;

/** Tika PDF 解析与物理页边界检查。附加文件和 OCR 不参与本轮文本入库。 */
final class PdfText {
    static final int MAX_BYTES = 10 * 1024 * 1024;
    private static final int MAX_PAGES = 30;
    static final int MAX_CHUNKS = 160;
    private static final int CHUNK_SIZE = 520;
    private static final int OVERLAP = 64;
    private static final Pattern POLICY_LINE = Pattern.compile(
            "规则编号[:：]BIZAGENT-REPLENISH-V1\\|预警覆盖天数[:：]3\\|目标覆盖天数[:：]7(?![0-9])");

    private PdfText() {}

    /** 读取受限文本 PDF，核对 Tika 产生的页序与 PDFBox 物理页总数一致。 */
    static Extracted parse(byte[] source, String registeredPolicy) {
        try {
            int count;
            try (var pdf = Loader.loadPDF(source)) {
                if (pdf.isEncrypted()) throw new InvalidPdf("PDF_ENCRYPTED");
                count = pdf.getNumberOfPages();
                if (count < 1 || count > MAX_PAGES) throw new InvalidPdf("PDF_PAGE_LIMIT");
            }
            var pages = new Pages();
            var configuration = new PDFParserConfig();
            var ocr = new OcrConfig();
            ocr.setStrategy(OcrConfig.Strategy.NO_OCR);
            configuration.setOcr(ocr);
            configuration.setExtractActions(false);
            configuration.setExtractInlineImages(false);
            configuration.setExtractAnnotationText(false);
            configuration.setExtractAcroFormContent(false);
            var context = new ParseContext();
            context.set(PDFParserConfig.class, configuration);
            context.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractor() {
                @Override public boolean shouldParseEmbedded(Metadata metadata, ParseContext context) { return false; }
                @Override public void parseEmbedded(TikaInputStream stream, ContentHandler handler, Metadata metadata,
                                                    ParseContext context, boolean outputHtml) {}
            });
            try (var stream = TikaInputStream.get(source)) {
                new PDFParser().parse(stream, pages, new Metadata(), context);
            }
            if (count != pages.text.size()) throw new InvalidPdf("PDF_PAGE_MAPPING");
            if (pages.text.stream().allMatch(String::isBlank)) throw new InvalidPdf("PDF_NO_TEXT");
            return new Extracted(count, chunk(pages.text, registeredPolicy));
        } catch (InvalidPdf problem) {
            throw problem;
        } catch (org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException encrypted) {
            throw new InvalidPdf("PDF_ENCRYPTED");
        } catch (Exception unreadable) {
            throw new InvalidPdf("PDF_INVALID");
        }
    }

    /** 每个切片只来自一个物理页。规则标记只在明确登记且文档仅含一条规范声明时生效。 */
    private static List<Slice> chunk(List<String> pages, String policy) {
        var compactDoc = compact(String.join("\n", pages));
        int declaration = compactDoc.indexOf("规则编号");
        boolean validPolicy = REPLENISHMENT_POLICY.equals(policy) && declaration >= 0
                && compactDoc.indexOf("规则编号", declaration + 4) < 0 && POLICY_LINE.matcher(compactDoc).find();
        var slices = new ArrayList<Slice>();
        for (int page = 0; page < pages.size(); page++) {
            int[] points = pages.get(page).strip().codePoints().toArray();
            for (int start = 0; start < points.length; start += CHUNK_SIZE - OVERLAP) {
                int end = Math.min(points.length, start + CHUNK_SIZE);
                String text = new String(points, start, end - start).strip();
                if (!text.isBlank()) {
                    if (slices.size() >= MAX_CHUNKS) throw new InvalidPdf("PDF_TEXT_LIMIT");
                    slices.add(new Slice(page + 1, text, validPolicy && POLICY_LINE.matcher(compact(text)).find()));
                }
                if (end == points.length) break;
            }
        }
        if (slices.isEmpty()) throw new InvalidPdf("PDF_NO_TEXT");
        return List.copyOf(slices);
    }

    private static String compact(String text) {
        return text.replaceAll("[\\p{Z}\\s]", "");
    }

    /** Tika 4.2 PDF XHTML 的 page 容器在空白页也出现，避免后续页被提前编号。 */
    private static final class Pages extends DefaultHandler {
        private final List<String> text = new ArrayList<>();
        private final StringBuilder current = new StringBuilder();
        private int depth;
        private int pageDepth = -1;
        private int extracted;

        @Override
        public void startElement(String uri, String localName, String qName, org.xml.sax.Attributes attrs) {
            depth++;
            if ("div".equals(localName.isEmpty() ? qName : localName) && "page".equals(attrs.getValue("class"))) {
                pageDepth = depth;
                current.setLength(0);
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) throws SAXException {
            if (pageDepth >= 0) {
                extracted += length;
                if (extracted > 120_000) throw new SAXException("PDF_TEXT_LIMIT");
                current.append(ch, start, length);
            }
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            if (pageDepth >= 0 && depth == pageDepth) {
                text.add(current.toString());
                pageDepth = -1;
            } else if (pageDepth >= 0 && "p".equals(localName.isEmpty() ? qName : localName)) {
                current.append('\n');
            }
            depth--;
        }
    }

    /** @param page 切片来自的物理页
     *  @param text 切片正文
     *  @param verifiedPolicy 是否包含唯一有效且已登记的政策声明
     */
    record Slice(int page, String text, boolean verifiedPolicy) {}
    /** @param pages PDF 物理页数
     *  @param slices 按页和页内位置排列的文本切片
     */
    record Extracted(int pages, List<Slice> slices) {}

    static final class InvalidPdf extends RuntimeException {
        InvalidPdf(String code) { super(code); }
    }
}
