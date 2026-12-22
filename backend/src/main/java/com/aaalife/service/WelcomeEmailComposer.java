package com.aaalife.service;

import org.springframework.web.util.HtmlUtils;

/**
 * 第 4 期注册欢迎邮件文案（纯函数，便于单测）：
 * - 轻松口吻；说明试运行、欢迎吐槽/建议并给出反馈邮箱；简述「半亩」初衷与愿景；
 * - 品牌只写「半亩」；HTML 对昵称/用户名/反馈邮箱全部转义；同时提供纯文本备用；
 * - 底部「半亩 · 试运行中」。
 */
public final class WelcomeEmailComposer {

    public static final String SUBJECT = "欢迎来到半亩 · 一封写给你的小信";
    public static final String DEFAULT_FEEDBACK_EMAIL = "1272183319@qq.com";

    private WelcomeEmailComposer() {
    }

    public static String subject() {
        return SUBJECT;
    }

    private static String effectiveFeedback(String feedbackEmail) {
        return feedbackEmail == null || feedbackEmail.isBlank() ? DEFAULT_FEEDBACK_EMAIL : feedbackEmail.strip();
    }

    private static String displayName(String nickname, String username) {
        if (nickname != null && !nickname.isBlank()) {
            return nickname.strip();
        }
        if (username != null && !username.isBlank()) {
            return username.strip();
        }
        return "朋友";
    }

    private static String htmlEscape(String value) {
        return HtmlUtils.htmlEscape(value == null ? "" : value, "UTF-8");
    }

    /** HTML 正文：动态值全部 HTML 转义；feedbackEmail 同时用于 mailto 链接与可见文本。 */
    public static String html(String username, String nickname, String feedbackEmail) {
        String name = htmlEscape(displayName(nickname, username));
        String account = htmlEscape(username == null ? "" : username.strip());
        String feedbackRaw = effectiveFeedback(feedbackEmail);
        String feedback = htmlEscape(feedbackRaw);
        String mailto = htmlEscape("mailto:" + feedbackRaw);
        return """
                <div style="margin:0;padding:0;background:#f6f3ec;">
                  <div style="max-width:600px;margin:0 auto;padding:32px 24px;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI','PingFang SC','Microsoft YaHei',sans-serif;color:#3d3a33;line-height:1.85;font-size:15px;background:#fffdf8;border-radius:12px;">
                    <p style="margin:0 0 18px;font-size:17px;font-weight:600;color:#3f5d45;">嗨，%s：</p>
                    <p style="margin:0 0 14px;">欢迎来到「半亩」，感谢你在这里种下第一颗日常，也感谢你的信任与支持。</p>
                    <p style="margin:0 0 14px;color:#5c6b57;">「半亩方塘一鉴开，天光云影共徘徊。」</p>
                    <p style="margin:0 0 14px;">我们想做的是一个安静、私密、只与重要的人分享日常影像的小地方——把日常收进一册温柔里。这里不需要热闹，也不必完美，几张照片、一段视频，都是认真生活过的痕迹。</p>
                    <p style="margin:0 0 14px;">想先跟你坦白一句：半亩目前还在<b>试运行期间</b>，可能会遇到一些奇怪的小问题，功能也还在一点点长大。遇到卡壳、看到不顺眼的地方，或者有任何吐槽和建议，都欢迎写信告诉我们：<a href="%s" style="color:#3f6b4a;">%s</a>。每一条反馈，我们都会认真看。</p>
                    <p style="margin:0 0 14px;">愿你在这里留下的每一帧，都被好好安放。</p>
                    <p style="margin:22px 0 4px;">—— 半亩</p>
                    <p style="margin:0;color:#8a8577;font-size:13px;">半亩 · 试运行中</p>
                    <p style="margin:6px 0 0;color:#a29c8d;font-size:12px;">（@%s，这是写给你的小信；如果不想再收到，直接忽略就好。）</p>
                  </div>
                </div>
                """.formatted(name, mailto, feedback, account);
    }

    /** 纯文本备用正文（不含 HTML 标签）。 */
    public static String text(String username, String nickname, String feedbackEmail) {
        String name = displayName(nickname, username);
        String account = username == null ? "" : username.strip();
        String feedback = effectiveFeedback(feedbackEmail);
        return "嗨，" + name + "：\n\n"
                + "欢迎来到「半亩」，感谢你在这里种下第一颗日常，也感谢你的信任与支持。\n\n"
                + "「半亩方塘一鉴开，天光云影共徘徊。」\n\n"
                + "我们想做的是一个安静、私密、只与重要的人分享日常影像的小地方——把日常收进一册温柔里。"
                + "这里不需要热闹，也不必完美，几张照片、一段视频，都是认真生活过的痕迹。\n\n"
                + "想先跟你坦白一句：半亩目前还在试运行期间，可能会遇到一些奇怪的小问题，功能也还在一点点长大。"
                + "遇到卡壳、看到不顺眼的地方，或者有任何吐槽和建议，都欢迎写信告诉我们：" + feedback + "。"
                + "每一条反馈，我们都会认真看。\n\n"
                + "愿你在这里留下的每一帧，都被好好安放。\n\n"
                + "—— 半亩\n"
                + "半亩 · 试运行中\n"
                + "（@" + account + "，这是写给你的小信；如果不想再收到，直接忽略就好。）\n";
    }
}
