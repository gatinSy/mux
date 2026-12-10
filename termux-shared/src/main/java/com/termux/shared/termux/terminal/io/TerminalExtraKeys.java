package com.termux.shared.termux.terminal.io;

import android.os.Build;
import android.view.KeyEvent;
import android.view.View;

import androidx.annotation.NonNull;

import com.google.android.material.button.MaterialButton;
import com.termux.shared.termux.extrakeys.ExtraKeyButton;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.extrakeys.SpecialButton;
import com.termux.terminal.TerminalSession;
import com.termux.view.TerminalView;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.WeakHashMap;

import static com.termux.shared.termux.extrakeys.ExtraKeysConstants.PRIMARY_KEY_CODES_FOR_STRINGS;


public class TerminalExtraKeys implements ExtraKeysView.IExtraKeysView {

    private final TerminalView mTerminalView;

    /** Upper bound for the release queue of a single button, in case a release is never reported. */
    private static final int MAX_PRESSED_KEYS_PER_BUTTON = 32;

    /**
     * Key codes pressed by each toolbar button that still need a release event, so that a release
     * can be reported when the finger is lifted instead of immediately after the press. The keys
     * are weak so that buttons replaced when the toolbar is reloaded cannot be kept alive by a
     * press whose release never arrived.
     */
    private final Map<View, Deque<Integer>> mPressedKeyCodes = new WeakHashMap<>();

    public TerminalExtraKeys(@NonNull TerminalView terminalView) {
        mTerminalView = terminalView;
    }

    @Override
    public void onExtraKeyButtonClick(View view, ExtraKeyButton buttonInfo, MaterialButton button, int repeatCount) {
        if (buttonInfo.isMacro()) {
            String[] keys = buttonInfo.getKey().split(" ");
            boolean ctrlDown = false;
            boolean altDown = false;
            boolean shiftDown = false;
            boolean fnDown = false;
            for (String key : keys) {
                if (SpecialButton.CTRL.getKey().equals(key)) {
                    ctrlDown = true;
                } else if (SpecialButton.ALT.getKey().equals(key)) {
                    altDown = true;
                } else if (SpecialButton.SHIFT.getKey().equals(key)) {
                    shiftDown = true;
                } else if (SpecialButton.FN.getKey().equals(key)) {
                    fnDown = true;
                } else {
                    onTerminalExtraKeyButtonClick(view, key, ctrlDown, altDown, shiftDown, fnDown, repeatCount);
                    ctrlDown = false; altDown = false; shiftDown = false; fnDown = false;
                }
            }
        } else {
            onTerminalExtraKeyButtonClick(view, buttonInfo.getKey(), false, false, false, false, repeatCount);
        }
    }

    @Override
    public void onExtraKeyButtonRelease(View view, ExtraKeyButton buttonInfo, MaterialButton button) {
        while (true) {
            final Integer keyCode;
            synchronized (mPressedKeyCodes) {
                final Deque<Integer> keyCodes = mPressedKeyCodes.get(view);
                keyCode = keyCodes == null ? null : keyCodes.pollLast();
                if (keyCodes != null && keyCodes.isEmpty()) mPressedKeyCodes.remove(view);
            }
            if (keyCode == null) return;
            mTerminalView.releaseExtraKey(keyCode);
        }
    }

    protected void onTerminalExtraKeyButtonClick(View view, String key, boolean ctrlDown, boolean altDown, boolean shiftDown, boolean fnDown, int repeatCount) {
        if (PRIMARY_KEY_CODES_FOR_STRINGS.containsKey(key)) {
            Integer keyCode = PRIMARY_KEY_CODES_FOR_STRINGS.get(key);
            if (keyCode == null) return;
            int metaState = 0;
            if (ctrlDown) metaState |= KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
            if (altDown) metaState |= KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
            if (shiftDown) metaState |= KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
            if (fnDown) metaState |= KeyEvent.META_FUNCTION_ON;

            KeyEvent keyEvent = new KeyEvent(0, 0, KeyEvent.ACTION_UP, keyCode, Math.max(0, repeatCount), metaState);
            mTerminalView.onKeyDown(keyCode, keyEvent);

            // A held button only needs one release, so repeats do not add more keys to release.
            if (repeatCount == 0 && mTerminalView.isKittyEventTypesEnabled()) {
                synchronized (mPressedKeyCodes) {
                    Deque<Integer> keyCodes = mPressedKeyCodes.get(view);
                    if (keyCodes == null) {
                        keyCodes = new ArrayDeque<>();
                        mPressedKeyCodes.put(view, keyCodes);
                    }
                    if (keyCodes.size() < MAX_PRESSED_KEYS_PER_BUTTON) keyCodes.addLast(keyCode);
                }
            }
        } else {
            // not a control char
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                key.codePoints().forEach(codePoint -> {
                    mTerminalView.inputCodePoint(TerminalView.KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD, codePoint, ctrlDown, altDown);
                });
            } else {
                TerminalSession session = mTerminalView.getCurrentSession();
                if (session != null && key.length() > 0)
                    session.write(key);
            }
        }
    }

    @Override
    public boolean performExtraKeyButtonHapticFeedback(View view, ExtraKeyButton buttonInfo, MaterialButton button) {
        return false;
    }

}
