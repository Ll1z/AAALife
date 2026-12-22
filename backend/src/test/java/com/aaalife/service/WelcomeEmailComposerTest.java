package com.aaalife.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 4 期逻辑单测：注册欢迎邮件内容/转义/试运行声明/反馈邮箱/初衷愿景。
 */
class WelcomeEmailComposerTest {

    @Test
    void subject_and_brand() {
        assertEquals("欢迎来到半亩 · 一封写给你的小信", WelcomeEmailComposer.subject());
        String html = WelcomeEmailComposer.html("alice", "小半", "1272183319@qq.com");
        assertTrue(html.contains("半亩"));
        assertTrue(html.contains("半亩 · 试运行中"), "底部声明");
        assertFalse(html.contains("拾光"), "品牌只写「半亩」");
    }

    @Test
    void html_containsAllRequiredCopy() {
        String html = WelcomeEmailComposer.html("alice", "小半", "1272183319@qq.com");
        for (String keyword : new String[]{"感谢", "试运行", "奇怪", "吐槽", "建议", "1272183319@qq.com",
                "半亩方塘一鉴开", "天光云影共徘徊", "安静", "私密", "重要的人", "日常影像", "一册温柔",
                "mailto:1272183319@qq.com", "半亩 · 试运行中"}) {
            assertTrue(html.contains(keyword), "HTML 缺少文案: " + keyword);
        }
        assertTrue(html.startsWith("<div"), "HTML 片段");
        assertTrue(html.contains("小半"));
        assertTrue(html.contains("@alice"));
    }

    @Test
    void text_containsAllRequiredCopy_andNoHtmlTags() {
        String text = WelcomeEmailComposer.text("alice", "小半", "1272183319@qq.com");
        for (String keyword : new String[]{"感谢", "试运行", "奇怪", "吐槽", "建议", "1272183319@qq.com",
                "半亩方塘一鉴开", "天光云影共徘徊", "安静", "私密", "重要的人", "日常影像", "一册温柔",
                "半亩 · 试运行中"}) {
            assertTrue(text.contains(keyword), "纯文本缺少文案: " + keyword);
        }
        assertFalse(text.contains("<div"));
        assertFalse(text.contains("&lt;"));
        assertFalse(text.contains("mailto:"));
    }

    @Test
    void html_escapesNicknameUsernameAndFeedbackEmail() {
        String maliciousNick = "<script>alert(\"x\")</script>&";
        String maliciousUser = "a<b>c&d";
        String maliciousFeedback = "x\"><img src=x onerror=alert(1)>@example.com";
        String html = WelcomeEmailComposer.html(maliciousUser, maliciousNick, maliciousFeedback);
        assertFalse(html.contains("<script>"), "昵称/用户名原始标签绝不能出现在 HTML 中");
        assertFalse(html.contains("<img"), "反馈邮箱原始标签绝不能出现在 HTML 中");
        assertFalse(html.contains(maliciousNick));
        assertFalse(html.contains(maliciousUser));
        assertTrue(html.contains("&lt;script&gt;"));
        assertTrue(html.contains("a&lt;b&gt;c&amp;d"));
        assertTrue(html.contains("&lt;img src=x onerror=alert(1)&gt;"));
        // 纯文本不做 HTML 转义（应保留原昵称、无 &lt; 实体）
        String text = WelcomeEmailComposer.text("alice", "小半<3", "1272183319@qq.com");
        assertTrue(text.contains("小半<3"));
        assertFalse(text.contains("&lt;"));
    }

    @Test
    void blankNicknameFallsBackToUsername_orFriend() {
        assertTrue(WelcomeEmailComposer.html("alice", "   ", null).contains("嗨，alice："));
        assertTrue(WelcomeEmailComposer.html("", "", null).contains("嗨，朋友："));
        assertEquals(WelcomeEmailComposer.DEFAULT_FEEDBACK_EMAIL,
                WelcomeEmailComposer.DEFAULT_FEEDBACK_EMAIL);
        assertTrue(WelcomeEmailComposer.text("alice", "小半", "  ").contains("1272183319@qq.com"),
                "反馈邮箱为空时回退默认 QQ 邮箱");
        assertTrue(WelcomeEmailComposer.html("alice", "小半", "").contains("mailto:1272183319@qq.com"));
    }

    @Test
    void composer_isPure_deterministic() {
        assertEquals(WelcomeEmailComposer.html("alice", "小半", "1272183319@qq.com"),
                WelcomeEmailComposer.html("alice", "小半", "1272183319@qq.com"));
        assertEquals(WelcomeEmailComposer.text("alice", "小半", "1272183319@qq.com"),
                WelcomeEmailComposer.text("alice", "小半", "1272183319@qq.com"));
    }
}
