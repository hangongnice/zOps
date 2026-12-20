package com.aiops.agent;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 无人值守巡检的自动回答。
 *
 * <p>巡检没有人在屏幕前：模型如果输出选项卡或反问，这一轮就会以问题结束，
 * 巡检拿不到结论（以前还会被记成「正常」）。这里验证自动选择的口径：
 * 推荐项优先、没有推荐选第一项、表单/自由提问让模型自己决定、普通文本不干预。
 */
class AutoAnswerTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private static String fence(String json) {
        return "想先看哪方面？\n```genui\n" + json + "\n```";
    }

    @Test
    void choice_prefersRecommendedOption() {
        String text = fence("""
            {"type":"choice","title":"想先看哪方面?","options":[
              {"label":"磁盘空间","desc":"哪个分区快满了"},
              {"label":"整体健康巡检","desc":"一次看个大概","recommended":true}
            ]}""");

        AutoAnswer.Reply reply = AutoAnswer.pick(text, mapper);

        assertNotNull(reply);
        assertEquals("整体健康巡检", reply.text());
        assertTrue(reply.note().contains("整体健康巡检"), "系统说明里要写清选了什么");
    }

    @Test
    void choice_withoutRecommendation_takesFirstOption() {
        String text = fence("{\"type\":\"choice\",\"options\":["
            + "{\"label\":\"先看磁盘\"},{\"label\":\"先看内存\"}]}");

        AutoAnswer.Reply reply = AutoAnswer.pick(text, mapper);

        assertNotNull(reply);
        assertEquals("先看磁盘", reply.text());
    }

    @Test
    void choice_supportsShortStringOptions_andValueField() {
        String shortForm = fence("{\"type\":\"choice\",\"options\":[\"A\",\"B\"]}");
        assertEquals("A", AutoAnswer.pick(shortForm, mapper).text());

        String withValue = fence("{\"type\":\"choice\",\"options\":["
            + "{\"label\":\"直接修\",\"value\":\"请直接修复并重启\",\"recommended\":true}]}");
        assertEquals("请直接修复并重启", AutoAnswer.pick(withValue, mapper).text());
    }

    @Test
    void multi_selectsAllRecommendedOptions() {
        String text = fence("{\"type\":\"multi\",\"options\":["
            + "{\"label\":\"磁盘\",\"recommended\":true},"
            + "{\"label\":\"内存\",\"recommended\":true},"
            + "{\"label\":\"网络\"}]}");

        AutoAnswer.Reply reply = AutoAnswer.pick(text, mapper);

        assertNotNull(reply);
        assertTrue(reply.text().contains("磁盘"));
        assertTrue(reply.text().contains("内存"));
        assertTrue(!reply.text().contains("网络"), "没标推荐的项不应被自动勾选");
    }

    @Test
    void form_cannotBeFilledUnattended_letsModelDecide() {
        String text = fence("{\"type\":\"form\",\"fields\":[{\"label\":\"MySQL 版本\"}]}");

        AutoAnswer.Reply reply = AutoAnswer.pick(text, mapper);

        assertNotNull(reply);
        assertEquals(AutoAnswer.PROCEED, reply.text());
        assertTrue(reply.note().contains("自行判断"));
    }

    @Test
    void plainQuestion_withoutGenUi_letsModelDecide() {
        AutoAnswer.Reply reply = AutoAnswer.pick("你想先查磁盘还是内存？", mapper);

        assertNotNull(reply);
        assertEquals(AutoAnswer.PROCEED, reply.text());
    }

    @Test
    void normalConclusion_isNotTouched() {
        assertNull(AutoAnswer.pick("巡检完成，一切正常。", mapper));
    }

    @Test
    void brokenGenUiJson_isIgnored() {
        // JSON 坏了不能猜；这轮没有问号/反问语气，就当普通文本返回 null
        assertNull(AutoAnswer.pick("开始检查\n```genui\n{\"type\":\"choice\",\"options\":[\n```", mapper));
    }
}
