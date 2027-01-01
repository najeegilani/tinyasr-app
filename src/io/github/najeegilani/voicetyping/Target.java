package io.github.najeegilani.voicetyping;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.InputMethod;
import android.annotation.TargetApi;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.SurroundingText;

/**
 * The text field that has the focus, in whatever app. From Android 13 an accessibility service can type into it the
 * way a keyboard does; before that the field's text is set as a whole, with the new words at the cursor.
 */
class Target {
    private final AccessibilityService service;

    Target(AccessibilityService service) { this.service = service; }

    /** Writes text at the cursor, with a space before it where one is due. False if there is no field to write to. */
    boolean write(String text) {
        return Build.VERSION.SDK_INT >= 33 && commit(text) || setText(text);
    }

    /** The app the field belongs to, or null. */
    String app() {
        if (Build.VERSION.SDK_INT >= 33) {
            EditorInfo info = editor();
            if (info != null) return info.packageName;
        }
        AccessibilityNodeInfo n = focused();
        return n == null || n.getPackageName() == null ? null : n.getPackageName().toString();
    }

    boolean password() {
        if (Build.VERSION.SDK_INT >= 33) {
            EditorInfo info = editor();
            if (info != null) return isPassword(info.inputType);
        }
        AccessibilityNodeInfo n = focused();
        return n != null && n.isPassword();
    }

    static boolean isPassword(int type) {
        int variation = type & InputType.TYPE_MASK_VARIATION;
        switch (type & InputType.TYPE_MASK_CLASS) {
            case InputType.TYPE_CLASS_TEXT:
                return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                        || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                        || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
            case InputType.TYPE_CLASS_NUMBER:
                return variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
            default:
                return false;
        }
    }

    /** What the focused field says around the cursor, or null if there is no field or it is a password. */
    String read() {
        if (password()) return null;
        if (Build.VERSION.SDK_INT >= 33) {
            String s = surrounding();
            if (s != null) return s;
        }
        AccessibilityNodeInfo n = focused();
        if (n == null || !n.isEditable()) return null;
        return n.isShowingHintText() || n.getText() == null ? "" : n.getText().toString();
    }

    @TargetApi(33) private String surrounding() {
        InputMethod m = service.getInputMethod();
        InputMethod.AccessibilityInputConnection c = m == null || !m.getCurrentInputStarted() ? null : m.getCurrentInputConnection();
        SurroundingText s = c == null ? null : c.getSurroundingText(5000, 5000, 0);
        return s == null ? null : s.getText().toString();
    }

    // ---- Android 13 and later ----

    @TargetApi(33) private EditorInfo editor() {
        InputMethod m = service.getInputMethod();
        return m != null && m.getCurrentInputStarted() ? m.getCurrentInputEditorInfo() : null;
    }

    @TargetApi(33) private boolean commit(String text) {
        InputMethod m = service.getInputMethod();
        InputMethod.AccessibilityInputConnection c = m == null || !m.getCurrentInputStarted() ? null : m.getCurrentInputConnection();
        if (c == null) return false;
        SurroundingText s = c.getSurroundingText(1, 0, 0);
        // no answer: the connection is stale, or the field does not support this; then prefer the other way
        if (s == null && setText(text)) return true;
        CharSequence before = s == null ? "" : s.getText().subSequence(0, Math.max(0, Math.min(s.getSelectionStart(), s.getText().length())));
        c.commitText(join(before, text), 1, null);
        return true;
    }

    // ---- before ----

    AccessibilityNodeInfo focused() { return service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT); }

    private boolean setText(String text) {
        AccessibilityNodeInfo n = focused();
        if (n == null || !n.isEditable()) return false;
        CharSequence old = n.isShowingHintText() || n.getText() == null ? "" : n.getText();
        int a = n.getTextSelectionStart(), b = n.getTextSelectionEnd(), len = old.length();
        if (a < 0 || b < 0 || a > len || b > len) a = b = len;
        int from = Math.min(a, b), to = Math.max(a, b);
        String head = old.subSequence(0, from) + join(old.subSequence(0, from), text);
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, head + old.subSequence(to, len));
        if (!n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false;
        args = new Bundle();
        args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, head.length());
        args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, head.length());
        n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args);
        return true;
    }

    /** text with a space before it, unless it goes to the start of a line or after a space or an opening bracket. */
    static String join(CharSequence before, String text) {
        if (before.length() == 0 || text.isEmpty()) return text;
        char b = before.charAt(before.length() - 1);
        if (Character.isWhitespace(b) || "([{\"'«“‘@#/".indexOf(b) >= 0 || ".,?!;:،۔؟".indexOf(text.charAt(0)) >= 0) return text;
        return " " + text;
    }
}
