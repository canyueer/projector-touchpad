package com.projectortouchpad.lan;

import android.os.Bundle;
import android.util.Base64;
import android.view.accessibility.AccessibilityNodeInfo;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;

final class TextInput {
    private AccessibilityNodeInfo target;
    private String lastDraft;

    String begin(AccessibilityNodeInfo focused) {
        close();
        if (!canEdit(focused)) {
            return "请先点中投影上的普通输入框";
        }
        target = AccessibilityNodeInfo.obtain(focused);
        return "投影输入框已就绪";
    }

    String update(AccessibilityNodeInfo focused, String encoded) {
        if (target == null) return null;
        if (!canEdit(focused) || !target.equals(focused)) {
            close();
            return "投影输入框已变化，请关闭键盘并重新选中输入框";
        }
        String draft;
        try {
            draft = encoded.equals("-") ? "" : StandardCharsets.UTF_8.newDecoder().decode(
                    ByteBuffer.wrap(Base64.decode(encoded, Base64.URL_SAFE | Base64.NO_WRAP))).toString();
        } catch (IllegalArgumentException | CharacterCodingException malformed) {
            return "这段文字无法发送";
        }
        if (!focused.isMultiLine()) draft = draft.replaceAll("\\r\\n|[\\r\\n]", " ");
        if (draft.equals(lastDraft)) return null;
        Bundle value = new Bundle();
        value.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, draft);
        if (!focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value)) {
            close();
            return "此输入框不支持手机文字同步";
        }
        lastDraft = draft;
        return null;
    }

    void close() {
        if (target != null) target.recycle();
        target = null;
        lastDraft = null;
    }

    static boolean canEdit(AccessibilityNodeInfo node) {
        return node != null && node.isEditable() && node.isEnabled() && !node.isPassword();
    }

}
