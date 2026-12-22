package com.aaalife.service;

import org.springframework.web.util.HtmlUtils;

/**
 * 第 4 期注册欢迎邮件文案（纯函数，便于单测）。
 *
 * <p>2026-12-22 晚按用户提供的最终文案更新：</p>
 * <ul>
 *   <li>称呼使用注册用户名（用户名为空时才回退昵称/「朋友」）；</li>
 *   <li>保留试运行声明、反馈邮箱、设计初衷/愿景、隐私保证句（个人数据不会被授权外个人/单位获取）；</li>
 *   <li>品牌只写「半亩」；底部「半亩 · 试运行中」；HTML 对所有动态值转义；同时提供纯文本备用。</li>
 * </ul>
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

    /** 文案里的 {用户名}：优先注册用户名；用户名为空才回退昵称/「朋友」。 */
    private static String greetingName(String username, String nickname) {
        if (username != null && !username.isBlank()) {
            return username.strip();
        }
        if (nickname != null && !nickname.isBlank()) {
            return nickname.strip();
        }
        return "朋友";
    }

    private static String htmlEscape(String value) {
        return HtmlUtils.htmlEscape(value == null ? "" : value, "UTF-8");
    }

    /** HTML 正文：动态值全部 HTML 转义；feedbackEmail 同时用于 mailto 链接与可见文本。 */
    public static String html(String username, String nickname, String feedbackEmail) {
        String name = htmlEscape(greetingName(username, nickname));
        String feedbackRaw = effectiveFeedback(feedbackEmail);
        String feedback = htmlEscape(feedbackRaw);
        String mailto = htmlEscape("mailto:" + feedbackRaw);
        return """
                <div style="margin:0;padding:0;background:#f6f3ec;">
                  <div style="max-width:600px;margin:0 auto;padding:32px 24px;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI','PingFang SC','Microsoft YaHei',sans-serif;color:#3d3a33;line-height:1.85;font-size:15px;background:#fffdf8;border-radius:12px;">
                    <p style="margin:0 0 18px;font-size:17px;font-weight:600;color:#3f5d45;">嗨，%s：</p>
                    <p style="margin:0 0 14px;">欢迎来到「半亩」，感谢你在这里种下第一颗日常，也感谢你的信任与支持。</p>
                    <p style="margin:0 0 14px;color:#5c6b57;">「半亩方塘一鉴开，天光云影共徘徊。」</p>
                    <p style="margin:0 0 14px;">我想做的是一个安静、私密、只与重要的人分享日常影像的小地方——把日常收进一册温柔里。这里不需要热闹，不必完美，几张照片、一段视频，都是认真生活过的痕迹。</p>
                    <p style="margin:0 0 14px;">半亩目前还在<b>试运行期间</b>，可能会遇到一些奇怪的小问题，功能也还在一点点长大。遇到bug、看到不顺眼的地方，或者有任何吐槽和建议，欢迎与我联系：<a href="%s" style="color:#3f6b4a;">%s</a>。每一条反馈我都会认真看。</p>
                    <p style="margin:18px 0 14px;padding:12px 14px;background:#f2f6ef;border-left:3px solid #7b9a7e;border-radius:4px;color:#3f5142;">我向所有用户保证你的个人数据不会以任何理由被授权外的个人或单位获取。</p>
                    <p style="margin:0 0 14px;">愿你在这里留下的每一帧，都被好好安放。</p>
                    <p style="margin:22px 0 4px;">—— 半亩</p>
                    <p style="margin:0;color:#8a8577;font-size:13px;">半亩 · 试运行中</p>
                  </div>
                </div>
                """.formatted(name, mailto, feedback);
    }

    /** 纯文本备用正文（不含 HTML 标签）；与用户提供的文案逐段一致。 */
    public static String text(String username, String nickname, String feedbackEmail) {
        String name = greetingName(username, nickname);
        String feedback = effectiveFeedback(feedbackEmail);
        return "嗨，" + name + "：\n\n"
                + "欢迎来到「半亩」，感谢你在这里种下第一颗日常，也感谢你的信任与支持。\n\n"
                + "「半亩方塘一鉴开，天光云影共徘徊。」\n\n"
                + "我想做的是一个安静、私密、只与重要的人分享日常影像的小地方——把日常收进一册温柔里。"
                + "这里不需要热闹，不必完美，几张照片、一段视频，都是认真生活过的痕迹。\n\n"
                + "半亩目前还在试运行期间，可能会遇到一些奇怪的小问题，功能也还在一点点长大。"
                + "遇到bug、看到不顺眼的地方，或者有任何吐槽和建议，欢迎与我联系：" + feedback + "。"
                + "每一条反馈我都会认真看。\n\n"
                + "我向所有用户保证你的个人数据不会以任何理由被授权外的个人或单位获取。\n\n"
                + "愿你在这里留下的每一帧，都被好好安放。\n\n"
                + "—— 半亩\n\n"
                + "半亩 · 试运行中\n";
    }
}
