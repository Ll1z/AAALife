package com.aaalife.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 4 期逻辑单测：注册欢迎邮件最终文案（2026-12-22 用户提供版）——
 * 用户名问候、试运行、反馈邮箱、初衷/愿景、隐私保证句、纯文本与 HTML 一致、动态值转义。
 */
class WelcomeEmailComposerTest {

    private static final String[] REQUIRED_COPY = {
            "感谢你在这里种下第一颗日常，也感谢你的信任与支持",
            "半亩方塘一鉴开，天光云影共徘徊",
            "我想做的是一个安静、私密、只与重要的人分享日常影像的小地方——把日常收进一册温柔里",
            "这里不需要热闹，不必完美，几张照片、一段视频，都是认真生活过的痕迹",
            "试运行期间",
            "可能会遇到一些奇怪的小问题，功能也还在一点点长大",
            "遇到bug、看到不顺眼的地方，或者有任何吐槽和建议",
            "每一条反馈我都会认真看",
            "我向所有用户保证你的个人数据不会以任何理由被授权外的个人或单位获取",
            "愿你在这里留下的每一帧，都被好好安放",
            "—— 半亩",
            "半亩 · 试运行中",
            "1272183319@qq.com"
    };

    @Test
    void subject_and_brand() {
        assertEquals("欢迎来到半亩 · 一封写给你的小信", WelcomeEmailComposer.subject());
        String html = WelcomeEmailComposer.html("alice", "小半", "1272183319@qq.com");
        assertTrue(html.contains("半亩"));
        assertTrue(html.contains("半亩 · 试运行中"), "底部声明");
        assertFalse(html.contains("拾光"), "品牌只写「半亩」");
    }

    @Test
    void greeting_usesUsername_evenWhenNicknamePresent() {
        String html = WelcomeEmailComposer.html("alice", "小半", "1272183319@qq.com");
        String text = WelcomeEmailComposer.text("alice", "小半", "1272183319@qq.com");
        assertTrue(html.contains("嗨，alice："), "欢迎邮件按用户提供的 {用户名} 使用注册用户名");
        assertTrue(text.startsWith("嗨，alice：\n\n"));
        assertFalse(html.contains("嗨，小半："), "有用户名时不使用昵称作为称呼");
        assertFalse(html.contains("@alice"), "最终文案已去掉旧版账号脚注");
    }

    @Test
    void html_containsAllRequiredCopy() {
        String html = WelcomeEmailComposer.html("alice", "小半", "1272183319@qq.com");
        for (String keyword : REQUIRED_COPY) {
            assertTrue(html.contains(keyword), "HTML 缺少文案: " + keyword);
        }
        assertTrue(html.contains("mailto:1272183319@qq.com"), "反馈邮箱可点击");
        assertTrue(html.startsWith("<div"), "HTML 片段");
        // 旧版措辞不应再出现
        assertFalse(html.contains("我们想做的是"));
        assertFalse(html.contains("想先跟你坦白一句"));
        assertFalse(html.contains("卡壳"));
        assertFalse(html.contains("这是写给你的小信"));
    }

    @Test
    void text_isExactFinalCopy_andNoHtmlTags() {
        String text = WelcomeEmailComposer.text("alice", "小半", "1272183319@qq.com");
        String expected = "嗨，alice：\n\n"
                + "欢迎来到「半亩」，感谢你在这里种下第一颗日常，也感谢你的信任与支持。\n\n"
                + "「半亩方塘一鉴开，天光云影共徘徊。」\n\n"
                + "我想做的是一个安静、私密、只与重要的人分享日常影像的小地方——把日常收进一册温柔里。"
                + "这里不需要热闹，不必完美，几张照片、一段视频，都是认真生活过的痕迹。\n\n"
                + "半亩目前还在试运行期间，可能会遇到一些奇怪的小问题，功能也还在一点点长大。"
                + "遇到bug、看到不顺眼的地方，或者有任何吐槽和建议，欢迎与我联系：1272183319@qq.com。"
                + "每一条反馈我都会认真看。\n\n"
                + "我向所有用户保证你的个人数据不会以任何理由被授权外的个人或单位获取。\n\n"
                + "愿你在这里留下的每一帧，都被好好安放。\n\n"
                + "—— 半亩\n\n"
                + "半亩 · 试运行中\n";
        assertEquals(expected, text, "纯文本应与用户给定文案逐字一致（仅替换用户名与反馈邮箱）");
        assertFalse(text.contains("<div"));
        assertFalse(text.contains("&lt;"));
        assertFalse(text.contains("mailto:"));
        assertFalse(text.contains("我们想做的是"));
        assertFalse(text.contains("想先跟你坦白一句"));
    }

    @Test
    void html_escapesUsernameAndFeedbackEmail() {
        String maliciousUser = "a<b>c&d";
        String maliciousNick = "<script>alert(\"x\")</script>&";
        String maliciousFeedback = "x\"><img src=x onerror=alert(1)>@example.com";
        String html = WelcomeEmailComposer.html(maliciousUser, maliciousNick, maliciousFeedback);
        assertFalse(html.contains("<script>"), "昵称/用户名原始标签绝不能出现在 HTML 中");
        assertFalse(html.contains("<img"), "反馈邮箱原始标签绝不能出现在 HTML 中");
        assertFalse(html.contains(maliciousUser));
        assertFalse(html.contains(maliciousNick));
        assertTrue(html.contains("嗨，a&lt;b&gt;c&amp;d："));
        assertTrue(html.contains("&lt;img src=x onerror=alert(1)&gt;"));
        assertTrue(html.contains("a&lt;b&gt;c&amp;d"));
        // 纯文本不做 HTML 转义（保留用户名字面值、无 &lt; 实体）
        String text = WelcomeEmailComposer.text("alice<3", "小半", "1272183319@qq.com");
        assertTrue(text.contains("嗨，alice<3："));
        assertFalse(text.contains("&lt;"));
    }

    @Test
    void blankUsernameFallsBackToNickname_orFriend() {
        assertTrue(WelcomeEmailComposer.html("   ", "小半", null).contains("嗨，小半："));
        assertTrue(WelcomeEmailComposer.html("", "", null).contains("嗨，朋友："));
        assertTrue(WelcomeEmailComposer.text("", "  ", "  ").contains("嗨，朋友："));
        assertTrue(WelcomeEmailComposer.text("alice", "小半", "  ").contains("1272183319@qq.com"),
                "反馈邮箱为空时回退默认 QQ 邮箱");
        assertTrue(WelcomeEmailComposer.html("alice", "小半", "").contains("mailto:1272183319@qq.com"));
        assertEquals(WelcomeEmailComposer.DEFAULT_FEEDBACK_EMAIL, "1272183319@qq.com");
    }

    @Test
    void composer_isPure_deterministic() {
        assertEquals(WelcomeEmailComposer.html("alice", "小半", "1272183319@qq.com"),
                WelcomeEmailComposer.html("alice", "小半", "1272183319@qq.com"));
        assertEquals(WelcomeEmailComposer.text("alice", "小半", "1272183319@qq.com"),
                WelcomeEmailComposer.text("alice", "小半", "1272183319@qq.com"));
    }
}
