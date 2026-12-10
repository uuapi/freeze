package com.uuapi.freeze;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Tests for the forced-update dialog rule. The important direction is the negative one: a dialog
 * the user can already dismiss must never be touched, and release notes must not be mistaken for an
 * update prompt.
 */
public final class UpdateCopyTest {

    @Test
    public void dismissesAnUpdateDialogWithoutAnEscapeButton() {
        assertTrue(UpdateCopy.isForcedUpdate(
                "发现新版本", "修复了若干问题，请更新后继续使用", "立即更新", null, null));
        // "退出" is not an escape: it kills the app, which is what the forced flow wants.
        assertTrue(UpdateCopy.isForcedUpdate(
                "版本过低", "当前版本已无法使用，请升级到最新版本", "立即升级", "退出", null));
    }

    @Test
    public void leavesDismissibleDialogsAlone() {
        // The user already has a way out; interfering would only remove a choice.
        assertFalse(UpdateCopy.isForcedUpdate(
                "发现新版本", "建议更新到最新版本", "立即更新", "稍后再说", null));
        assertFalse(UpdateCopy.isForcedUpdate(
                "Update available", "A newer version is available", "Update", "Later", null));
        assertFalse(UpdateCopy.isForcedUpdate(
                "发现新版本", "建议更新", "立即更新", null, "下次提醒"));
    }

    @Test
    public void ignoresReleaseNotesAndUpToDateNotices() {
        assertFalse(UpdateCopy.isForcedUpdate(
                "更新内容", "1. 修复若干问题 2. 优化性能", "知道了", null, null));
        assertFalse(UpdateCopy.isForcedUpdate(
                "What's new", "Bug fixes and performance improvements", "OK", null, null));
        assertFalse(UpdateCopy.isForcedUpdate(
                "已是最新版本", "当前已是最新版本", "确定", null, null));
    }

    @Test
    public void ignoresDialogsThatAreNotAboutUpdating() {
        assertFalse(UpdateCopy.isForcedUpdate(
                "权限申请", "为了正常使用，请允许访问存储", "去设置", null, null));
        assertFalse(UpdateCopy.isForcedUpdate(
                "评分", "喜欢这个应用吗？", "去评分", "以后再说", null));
        assertFalse(UpdateCopy.isForcedUpdate(null, null, null, null, null));
        assertFalse(UpdateCopy.isForcedUpdate("", "", "", "", ""));
    }

    @Test
    public void usesTheBodyWhenThePositiveButtonIsMissing() {
        // Custom layouts report no button labels at all; the body still says what to do.
        assertTrue(UpdateCopy.isForcedUpdate(
                "版本过低", "请前往应用商店下载最新版本", null, null, null));
        assertFalse(UpdateCopy.isForcedUpdate(
                "版本过低", "您的版本已不再受支持", null, null, null));
    }

    @Test
    public void handlesEnglishCopy() {
        assertTrue(UpdateCopy.isForcedUpdate(
                "Update required", "This version is no longer supported", "Update now", null, null));
        assertFalse(UpdateCopy.isForcedUpdate(
                "Update required", "This version is no longer supported", "Update now", "Cancel", null));
    }
}
