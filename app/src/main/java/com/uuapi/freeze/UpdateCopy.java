package com.uuapi.freeze;

import java.util.Locale;

/**
 * Decides whether a dialog is a <em>forced</em> update dialog - one the user cannot escape without
 * updating - so that {@link UpdateDialogHook} can dismiss it.
 *
 * <p>This is the seventh layer, and it exists because the first six all try to make the app
 * <em>believe</em> it is up to date. When the verdict comes from the server ("please upgrade" with
 * no version number to clamp), no amount of request or response rewriting helps: the app never
 * compares anything, it just shows a dialog. Dropping that dialog is the only remaining option.
 *
 * <p>The rule is deliberately narrow, in both directions:
 * <ul>
 *   <li>the dialog must actually talk about updating (a "what's new" notice is vetoed by
 *       {@link #VETO_WORDS});</li>
 *   <li>and it must have <em>no</em> escape button. A dialog with {@code 稍后再说} / {@code Later}
 *       is left alone - the user can already dismiss it themselves, so interfering would only
 *       remove a choice. "退出" is <em>not</em> an escape: it kills the app, which is exactly what
 *       the forced-update flow wants.</li>
 * </ul>
 *
 * <p>Every input is a plain string and the result is a pure function, so the whole decision is
 * covered by {@code UpdateCopyTest} on the JVM.
 */
final class UpdateCopy {

    /** Words that mark the dialog as being about updating at all. */
    private static final String[] UPDATE_WORDS = {
            "更新", "升级", "新版本", "版本过低", "版本过旧", "版本太旧",
            "update", "upgrade", "new version", "newer version", "outdated",
    };

    /**
     * Words that mean the user has a way out of the dialog. Checked only on the negative / neutral
     * buttons, because those are the ones that "decline" the update.
     */
    private static final String[] ESCAPE_WORDS = {
            "取消", "稍后", "以后", "暂不", "暂缓", "跳过", "下次", "不再提醒", "残忍拒绝",
            "cancel", "later", "skip", "not now", "remind me", "no thanks", "maybe later",
    };

    /** Words that mean the positive button actually performs (or starts) the update. */
    private static final String[] ACTION_WORDS = {
            "立即", "马上", "现在", "前往", "去更新", "去升级", "下载", "安装", "更新", "升级",
            "update", "upgrade", "install", "download", "go to", "get it", "now",
    };

    /**
     * Copy that looks like an update dialog but must not be dismissed: release notes, "already up
     * to date" confirmations, and similar notices the user asked to see.
     */
    private static final String[] VETO_WORDS = {
            "更新内容", "更新日志", "更新说明", "更新公告", "更新详情", "版本信息",
            "已是最新", "已为最新", "无新版本", "最新版本已",
            "what's new", "whats new", "changelog", "release notes", "up to date", "no update",
    };

    private UpdateCopy() {
    }

    /**
     * @param title    dialog title, may be {@code null}
     * @param message  dialog body, may be {@code null}
     * @param positive positive button label, may be {@code null}
     * @param negative negative button label, may be {@code null}
     * @param neutral  neutral button label, may be {@code null}
     * @return {@code true} only for an update dialog with no way out
     */
    static boolean isForcedUpdate(
            String title, String message, String positive, String negative, String neutral) {
        String body = join(title, message);
        if (body.isEmpty()) {
            return false;
        }
        if (!containsAny(body, UPDATE_WORDS) || containsAny(body, VETO_WORDS)) {
            return false;
        }
        // An escape button means the user is not trapped, so leave the dialog to them.
        if (containsAny(negative, ESCAPE_WORDS) || containsAny(neutral, ESCAPE_WORDS)) {
            return false;
        }
        if (positive != null && containsAny(positive, ACTION_WORDS)) {
            return true;
        }
        // No usable positive label (custom layouts report none): fall back to the body only when it
        // tells the user to update, so an informational dialog is still left alone.
        return containsAny(body, ACTION_WORDS);
    }

    private static String join(String first, String second) {
        StringBuilder builder = new StringBuilder();
        if (first != null && !first.isEmpty()) {
            builder.append(first);
        }
        if (second != null && !second.isEmpty()) {
            if (builder.length() > 0) {
                builder.append(' ');
            }
            builder.append(second);
        }
        return builder.toString().toLowerCase(Locale.ROOT);
    }

    /**
     * The same decision for a custom dialog, where the only thing that can be read is a flat list of
     * texts from the view tree - there is no way to tell a title from a button.
     *
     * <p>Because roles are unknown the rule is stricter than {@link #isForcedUpdate}: an escape word
     * <em>anywhere</em> in the dialog vetoes it. A custom dialog that only offers "立即更新" is
     * dismissed; one that also shows "取消" or "稍后" is left to the user.
     */
    static boolean isForcedUpdateFromTexts(java.util.List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return false;
        }
        StringBuilder body = new StringBuilder();
        boolean escape = false;
        for (String text : texts) {
            if (text == null || text.isEmpty()) {
                continue;
            }
            body.append(text).append(' ');
            if (containsAny(text, ESCAPE_WORDS)) {
                escape = true;
            }
        }
        String merged = body.toString().toLowerCase(Locale.ROOT);
        if (!containsAny(merged, UPDATE_WORDS) || containsAny(merged, VETO_WORDS)) {
            return false;
        }
        if (escape) {
            return false;
        }
        return containsAny(merged, ACTION_WORDS);
    }

    private static boolean containsAny(String text, String[] words) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String word : words) {
            if (lower.contains(word)) {
                return true;
            }
        }
        return false;
    }
}
