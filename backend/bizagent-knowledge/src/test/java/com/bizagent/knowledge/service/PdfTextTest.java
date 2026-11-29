package com.bizagent.knowledge.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.bizagent.knowledge.api.KnowledgeQueries.REPLENISHMENT_POLICY;
import static org.junit.jupiter.api.Assertions.*;

/** 用物理空白页及仓库内的真实样本核对 Tika 的页码和规则定位。 */
class PdfTextTest {
    @Test
    void emptyPhysicalPageDoesNotShiftLaterCitation() throws Exception {
        byte[] bytes;
        try (var doc = new PDDocument(); var out = new ByteArrayOutputStream()) {
            writePage(doc, "FIRST-PHYSICAL-PAGE");
            doc.addPage(new PDPage());
            writePage(doc, "THIRD-PHYSICAL-PAGE");
            doc.save(out);
            bytes = out.toByteArray();
        }
        var parsed = PdfText.parse(bytes, null);
        assertEquals(3, parsed.pages());
        assertEquals(List.of(1, 3), parsed.slices().stream().map(PdfText.Slice::page).toList());
        assertTrue(parsed.slices().getLast().text().contains("THIRD-PHYSICAL-PAGE"));
    }

    @Test
    void onlyRegisteredPolicyCitationGetsTheStructuredMarkerOnPageTwo() throws Exception {
        for (String tenant : List.of("atlas", "boreal")) {
            var bytes = Files.readAllBytes(Path.of("..", "..", "docs", "knowledge-samples", tenant, "补货制度.pdf"));
            var registered = PdfText.parse(bytes, REPLENISHMENT_POLICY);
            assertEquals(2, registered.pages());
            assertEquals(List.of(2), registered.slices().stream().filter(PdfText.Slice::verifiedPolicy).map(PdfText.Slice::page).toList());
            assertFalse(PdfText.parse(bytes, null).slices().stream().anyMatch(PdfText.Slice::verifiedPolicy));
        }
    }

    @Test
    void malformedPdfHasNoPublishableSlices() {
        var failure = assertThrows(PdfText.InvalidPdf.class, () -> PdfText.parse("%PDF-1.4\ninvalid".getBytes(), null));
        assertEquals("PDF_INVALID", failure.getMessage());
    }

    private void writePage(PDDocument doc, String content) throws Exception {
        var page = new PDPage();
        doc.addPage(page);
        try (var stream = new PDPageContentStream(doc, page)) {
            stream.beginText();
            stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 13);
            stream.newLineAtOffset(72, 700);
            stream.showText(content);
            stream.endText();
        }
    }
}
