package com.bizagent.agent.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 服务端编译后的只读 UI。组件按引用使用同一答复中的已核验数据，避免重复保存业务事实。
 *
 * @param version 布局协议版本
 * @param nodes 保持模型编排顺序的根组件
 */
public record AgentUi(int version, List<Node> nodes) {
    /** 用户显式选择的视图格式。两种格式都使用原答复的统计口径。 */
    public enum PresentationFormat { BAR, TABLE }

    /**
     * @param type 白名单组件类型
     * @param title 服务端按数据视图赋予的标题
     * @param view 组件使用的受控展示口径
     * @param dataRef 已绑定的本轮证据编号，或服务端摘要和建议
     * @param columns 分组列数，窄屏由页面收为一列
     * @param children 分组内已核验的叶子组件
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Node(String type, String title, String view, String dataRef, Integer columns, List<Node> children) {}
}
