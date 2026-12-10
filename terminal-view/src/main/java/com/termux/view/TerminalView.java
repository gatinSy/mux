package com.termux.view;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Choreographer;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.ActionMode;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityManager;
import android.view.autofill.AutofillManager;
import android.view.autofill.AutofillValue;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.Scroller;

import java.util.concurrent.ConcurrentHashMap;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import com.termux.terminal.KeyHandler;
import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalRow;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TextStyle;
import com.termux.terminal.WcWidth;
import com.termux.view.textselection.TextSelectionCursorController;

/** View displaying and interacting with a {@link TerminalSession}. */
public final class TerminalView extends View {

    /** Log terminal view key and IME events. */
    private static boolean TERMINAL_VIEW_KEY_LOGGING_ENABLED = false;

    /** The currently displayed terminal session, whose emulator is {@link #mEmulator}. */
    public TerminalSession mTermSession;
    /** Our terminal emulator whose session is {@link #mTermSession}. */
    public TerminalEmulator mEmulator;

    public TerminalRenderer mRenderer;

    public TerminalViewClient mClient;

    /** Receives a callback whenever the terminal content is invalidated. */
    public interface OnInvalidateListener {
        void onTerminalViewInvalidated();
    }

    private OnInvalidateListener mOnInvalidateListener;

    private TextSelectionCursorController mTextSelectionCursorController;

    private Handler mTerminalCursorBlinkerHandler;
    private TerminalCursorBlinkerRunnable mTerminalCursorBlinkerRunnable;
    private int mTerminalCursorBlinkerRate;
    private boolean mCursorInvisibleIgnoreOnce;
    public static final int TERMINAL_CURSOR_BLINK_RATE_MIN = 100;
    public static final int TERMINAL_CURSOR_BLINK_RATE_MAX = 2000;

    private static final float SMOOTH_CURSOR_LONG_DURATION_SECONDS = 0.13f;
    private static final float SMOOTH_CURSOR_SHORT_DURATION_SECONDS = 0.04f;
    private static final float SMOOTH_CURSOR_TRAIL_SIZE = 0.7f;
    private static final float SMOOTH_CURSOR_SNAP_DISTANCE_PX = 0.5f;
    private static final long SMOOTH_CURSOR_PULSE_FRAME_MILLIS = 33;

    private boolean mSmoothCursorEnabled;
    private int mSmoothCursorOpacity = 100;
    private int mSmoothCursorBlinkRate;
    private boolean mSmoothCursorGlowEnabled;
    private int mSmoothCursorGlowIntensity;
    private float mSmoothCursorGlowRadius;

    private final float[] mSmoothCursorCorners = new float[8];
    private final float[] mSmoothCursorTargets = new float[8];
    private final float[] mSmoothCursorCornerTaus = new float[4];
    private final Path mSmoothCursorPath = new Path();
    private final Paint mSmoothCursorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mSmoothCursorGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mSmoothCursorBounds = new RectF();
    private final Rect mSmoothCursorDirtyRect = new Rect();
    private final Rect mSmoothCursorCurrentRect = new Rect();
    private final Rect mSmoothCursorOldDirtyRect = new Rect();

    private boolean mSmoothCursorTargetValid;
    private boolean mSmoothCursorMoving;
    private int mSmoothCursorLastRow = -1;
    private int mSmoothCursorLastCol = -1;
    private int mSmoothCursorLastStyle = -1;
    private float mSmoothCursorLastTopRowFloat = Float.NaN;
    private float mSmoothCursorLastFontWidth = Float.NaN;
    private int mSmoothCursorLastFontSpacing = -1;
    private int mSmoothCursorLastFontSpacingAndAscent = -1;
    private long mSmoothCursorLastFrameNanos;
    private float mSmoothCursorBlinkPhase;
    private float mSmoothCursorVisibility = 1.f;
    private boolean mSmoothCursorFrameScheduled;
    private boolean mSmoothCursorGlowPulse;
    private boolean mSmoothCursorSnapNext;
    private RadialGradient mSmoothCursorGlowGradient;
    private float mSmoothCursorGlowGradientRadius;
    private int mSmoothCursorGlowGradientColor;

    private final Choreographer.FrameCallback mSmoothCursorFrameCallback = this::onSmoothCursorFrame;

    /** The top row of text to display. Ranges from -activeTranscriptRows to 0. */
    int mTopRow;
    /** Draw the terminal for the live blur capture, without recapturing the cursor animation. */
    private boolean mBlurCapture;
    private boolean mLastAlternateBufferActive;
    private boolean mSmoothCursorPaused;
    private long mSmoothCursorLastPulseFrameMillis;

    int[] mDefaultSelectors = new int[]{-1,-1,-1,-1};

    float mScaleFactor = 1.f;
    final GestureAndScaleRecognizer mGestureRecognizer;

    /** Keep track of where mouse touch event started which we report as mouse scroll. */
    private int mMouseScrollStartX = -1, mMouseScrollStartY = -1;
    /** Keep track of the time when a touch event leading to sending mouse scroll events started. */
    private long mMouseStartDownTime = -1;

    final Scroller mScroller;

    /** What was left in from scrolling movement. */
    float mScrollRemainder;

    /** If non-zero, this is the last unicode code point received if that was a combining character. */
    int mCombiningAccent;

    /**
     * The current AutoFill type returned for {@link View#getAutofillType()} by {@link #getAutofillType()}.
     *
     * The default is {@link #AUTOFILL_TYPE_NONE} so that AutoFill UI, like toolbar above keyboard
     * is not shown automatically, like on Activity starts/View create. This value should be updated
     * to required value, like {@link #AUTOFILL_TYPE_TEXT} before calling
     * {@link AutofillManager#requestAutofill(View)} so that AutoFill UI shows. The updated value
     * set will automatically be restored to {@link #AUTOFILL_TYPE_NONE} in
     * {@link #autofill(AutofillValue)} so that AutoFill UI isn't shown anymore by calling
     * {@link #resetAutoFill()}.
     */
    @RequiresApi(api = Build.VERSION_CODES.O)
    private int mAutoFillType = AUTOFILL_TYPE_NONE;

    /**
     * The current AutoFill type returned for {@link View#getImportantForAutofill()} by
     * {@link #getImportantForAutofill()}.
     *
     * The default is {@link #IMPORTANT_FOR_AUTOFILL_NO} so that view is not considered important
     * for AutoFill. This value should be updated to required value, like
     * {@link #IMPORTANT_FOR_AUTOFILL_YES} before calling {@link AutofillManager#requestAutofill(View)}
     * so that Android and apps consider the view as important for AutoFill to process the request.
     * The updated value set will automatically be restored to {@link #IMPORTANT_FOR_AUTOFILL_NO} in
     * {@link #autofill(AutofillValue)} by calling {@link #resetAutoFill()}.
     */
    @RequiresApi(api = Build.VERSION_CODES.O)
    private int mAutoFillImportance = IMPORTANT_FOR_AUTOFILL_NO;

    /**
     * The current AutoFill hints returned for {@link View#getAutofillHints()} ()} by {@link #getAutofillHints()} ()}.
     *
     * The default is an empty `string[]`. This value should be updated to required value. The
     * updated value set will automatically be restored an empty `string[]` in
     * {@link #autofill(AutofillValue)} by calling {@link #resetAutoFill()}.
     */
    private String[] mAutoFillHints = new String[0];

    private final boolean mAccessibilityEnabled;

    /** Reported kitty sequences per key code, so matching release events can be reported too. */
    private final ConcurrentHashMap<Integer, KittyKeyState> mKittyKeyStates = new ConcurrentHashMap<>();

    /** Parts of a reported kitty sequence, kept so the matching release can be reported. */
    private static final class KittyKeyState {
        final int number;
        final String alternate;
        final int modifiers;
        final char finalChar;

        KittyKeyState(int number, String alternate, int modifiers, char finalChar) {
            this.number = number;
            this.alternate = alternate;
            this.modifiers = modifiers;
            this.finalChar = finalChar;
        }
    }

    /**
     * DECSET 2026 synchronized output: the running application batches screen updates, so full
     * redraws are held until it ends the frame or the safety timeout expires.
     */
    private static final long SYNCHRONIZED_OUTPUT_TIMEOUT_MS = 150;
    private Handler mSynchronizedOutputHandler;
    private boolean mSynchronizedOutputPending;
    /** Last synchronized output state read from the emulator, to re-arm on each new frame. */
    private boolean mSynchronizedOutputActive;
    /** Set when a frame held too long, so a crashed application cannot freeze the view. */
    private boolean mSynchronizedOutputExpired;
    private final Runnable mSynchronizedOutputTimeout = new Runnable() {
        @Override
        public void run() {
            mSynchronizedOutputPending = false;
            mSynchronizedOutputExpired = true;
            doInvalidate();
        }
    };

    /** The {@link KeyEvent} is generated from a virtual keyboard, like manually with the {@link KeyEvent#KeyEvent(int, int)} constructor. */
    public final static int KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD = KeyCharacterMap.VIRTUAL_KEYBOARD; // -1

    /** The {@link KeyEvent} is generated from a non-physical device, like if 0 value is returned by {@link KeyEvent#getDeviceId()}. */
    public final static int KEY_EVENT_SOURCE_SOFT_KEYBOARD = 0;

    private static final String LOG_TAG = "TerminalView";

    public TerminalView(Context context, AttributeSet attributes) { // NO_UCD (unused code)
        super(context, attributes);
        mGestureRecognizer = new GestureAndScaleRecognizer(context, new GestureAndScaleRecognizer.Listener() {

            boolean scrolledWithFinger;

            @Override
            public boolean onUp(MotionEvent event) {
                mScrollRemainder = 0.0f;
                if (mEmulator != null && mEmulator.isMouseTrackingActive() && !event.isFromSource(InputDevice.SOURCE_MOUSE) && !isSelectingText() && !scrolledWithFinger) {
                    // Quick event processing when mouse tracking is active - do not wait for check of double tapping
                    // for zooming.
                    sendMouseEventCode(event, TerminalEmulator.MOUSE_LEFT_BUTTON, true);
                    sendMouseEventCode(event, TerminalEmulator.MOUSE_LEFT_BUTTON, false);
                    return true;
                }
                scrolledWithFinger = false;
                return false;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent event) {
                if (mEmulator == null) return true;

                if (isSelectingText()) {
                    stopTextSelectionMode();
                    return true;
                }
                requestFocus();
                mClient.onSingleTapUp(event);
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e, float distanceX, float distanceY) {
                if (mEmulator == null) return true;
                if (mEmulator.isMouseTrackingActive() && e.isFromSource(InputDevice.SOURCE_MOUSE)) {
                    // If moving with mouse pointer while pressing button, report that instead of scroll.
                    // This means that we never report moving with button press-events for touch input,
                    // since we cannot just start sending these events without a starting press event,
                    // which we do not do for touch input, only mouse in onTouchEvent().
                    sendMouseEventCode(e, TerminalEmulator.MOUSE_LEFT_BUTTON_MOVED, true);
                } else {
                    scrolledWithFinger = true;
                    distanceY += mScrollRemainder;
                    int deltaRows = (int) (distanceY / mRenderer.mFontLineSpacing);
                    mScrollRemainder = distanceY - deltaRows * mRenderer.mFontLineSpacing;
                    doScroll(e, deltaRows);
                }
                return true;
            }

            @Override
            public boolean onScale(float focusX, float focusY, float scale) {
                if (mEmulator == null || isSelectingText()) return true;
                mScaleFactor *= scale;
                mScaleFactor = mClient.onScale(mScaleFactor);
                return true;
            }

            @Override
            public boolean onFling(final MotionEvent e2, float velocityX, float velocityY) {
                if (mEmulator == null) return true;
                // Do not start scrolling until last fling has been taken care of:
                if (!mScroller.isFinished()) return true;

                final boolean mouseTrackingAtStartOfFling = mEmulator.isMouseTrackingActive();
                // The alternate buffer has no scrollback, so a fling must keep sending row events.
                // Without this a flick in a TUI did nothing.
                final boolean alternateBufferAtStartOfFling = mEmulator.isAlternateBufferActive();
                final boolean rowEventFling = mouseTrackingAtStartOfFling || alternateBufferAtStartOfFling;
                float SCALE = 0.25f;
                if (rowEventFling) {
                    mScroller.fling(0, 0, 0, -(int) (velocityY * SCALE), 0, 0, -mEmulator.mRows / 2, mEmulator.mRows / 2);
                } else {
                    mScroller.fling(0, mTopRow, 0, -(int) (velocityY * SCALE), 0, 0, -mEmulator.getScreen().getActiveTranscriptRows(), 0);
                }

                post(new Runnable() {
                    private int mLastY = 0;

                    @Override
                    public void run() {
                        if (mouseTrackingAtStartOfFling != mEmulator.isMouseTrackingActive()) {
                            mScroller.abortAnimation();
                            return;
                        }
                        if (alternateBufferAtStartOfFling != mEmulator.isAlternateBufferActive()) {
                            mScroller.abortAnimation();
                            return;
                        }
                        if (mScroller.isFinished()) return;
                        boolean more = mScroller.computeScrollOffset();
                        int newY = mScroller.getCurrY();
                        int diff = rowEventFling ? (newY - mLastY) : (newY - mTopRow);
                        doScroll(e2, diff);
                        mLastY = newY;
                        if (more) post(this);
                    }
                });

                return true;
            }

            @Override
            public boolean onDown(float x, float y) {
                // Why is true not returned here?
                // https://developer.android.com/training/gestures/detector.html#detect-a-subset-of-supported-gestures
                // Although setting this to true still does not solve the following errors when long pressing in terminal view text area
                // ViewDragHelper: Ignoring pointerId=0 because ACTION_DOWN was not received for this pointer before ACTION_MOVE
                // Commenting out the call to mGestureDetector.onTouchEvent(event) in GestureAndScaleRecognizer#onTouchEvent() removes
                // the error logging, so issue is related to GestureDetector
                return false;
            }

            @Override
            public boolean onDoubleTap(MotionEvent event) {
                // Do not treat is as a single confirmed tap - it may be followed by zoom.
                return false;
            }

            @Override
            public void onLongPress(MotionEvent event) {
                if (mGestureRecognizer.isInProgress()) return;
                if (mClient.onLongPress(event)) return;
                if (!isSelectingText()) {
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    startTextSelectionMode(event);
                }
            }
        });
        mScroller = new Scroller(context);
        AccessibilityManager am = (AccessibilityManager) context.getSystemService(Context.ACCESSIBILITY_SERVICE);
        mAccessibilityEnabled = am.isEnabled();
    }



    /**
     * @param client The {@link TerminalViewClient} interface implementation to allow
     *                           for communication between {@link TerminalView} and its client.
     */
    public void setTerminalViewClient(TerminalViewClient client) {
        this.mClient = client;
    }

    /** Set the listener notified whenever the terminal content is invalidated. */
    public void setOnInvalidateListener(@Nullable OnInvalidateListener listener) {
        mOnInvalidateListener = listener;
    }

    /**
     * Draw the terminal for the live blur capture, with the cursor at its target position.
     *
     * The cursor animates through partial invalidations, which do not recapture the blur. Snapping
     * it to the target here keeps the blurred copy current instead of freezing a stale cursor.
     */
    public void drawForBlur(Canvas canvas) {
        mBlurCapture = true;
        float[] savedCorners = mSmoothCursorTargetValid ? mSmoothCursorCorners.clone() : null;
        float savedVisibility = mSmoothCursorVisibility;
        boolean savedMoving = mSmoothCursorMoving;
        try {
            if (mSmoothCursorTargetValid) {
                System.arraycopy(mSmoothCursorTargets, 0, mSmoothCursorCorners, 0,
                    mSmoothCursorCorners.length);
                mSmoothCursorVisibility = 1.f;
                mSmoothCursorMoving = false;
            }
            draw(canvas);
        } finally {
            if (savedCorners != null) {
                System.arraycopy(savedCorners, 0, mSmoothCursorCorners, 0, savedCorners.length);
            }
            mSmoothCursorVisibility = savedVisibility;
            mSmoothCursorMoving = savedMoving;
            mBlurCapture = false;
        }
    }

    @Override
    public void invalidate() {
        if (mEmulator != null && mEmulator.isSynchronizedOutputEnabled() && !mSynchronizedOutputExpired) {
            // DECSET 2026: the application is assembling a frame. Hold the full redraw until it
            // ends the frame, and force one through after the safety timeout in case it crashes.
            if (!mSynchronizedOutputPending) {
                mSynchronizedOutputPending = true;
                synchronizedOutputHandler().postDelayed(mSynchronizedOutputTimeout, SYNCHRONIZED_OUTPUT_TIMEOUT_MS);
            }
            return;
        }
        doInvalidate();
    }

    private void doInvalidate() {
        mSynchronizedOutputPending = false;
        if (mSynchronizedOutputHandler != null)
            mSynchronizedOutputHandler.removeCallbacks(mSynchronizedOutputTimeout);
        super.invalidate();
        notifyInvalidated();
    }

    private Handler synchronizedOutputHandler() {
        if (mSynchronizedOutputHandler == null)
            mSynchronizedOutputHandler = new Handler(Looper.getMainLooper());
        return mSynchronizedOutputHandler;
    }

    /** Drop any held synchronized output frame, like when switching sessions. */
    private void resetSynchronizedOutput() {
        mSynchronizedOutputPending = false;
        mSynchronizedOutputActive = false;
        mSynchronizedOutputExpired = false;
        if (mSynchronizedOutputHandler != null)
            mSynchronizedOutputHandler.removeCallbacks(mSynchronizedOutputTimeout);
    }

    @Override
    public void invalidate(Rect dirty) {
        // Partial invalidations are used by cursor and selection animations, which do not change
        // the terminal content sampled by the live blur.
        super.invalidate(dirty);
    }

    @Override
    public void invalidate(int l, int t, int r, int b) {
        super.invalidate(l, t, r, b);
    }

    private void notifyInvalidated() {
        if (mOnInvalidateListener != null) mOnInvalidateListener.onTerminalViewInvalidated();
    }

    /**
     * Sets whether terminal view key logging is enabled or not.
     *
     * @param value The boolean value that defines the state.
     */
    public void setIsTerminalViewKeyLoggingEnabled(boolean value) {
        TERMINAL_VIEW_KEY_LOGGING_ENABLED = value;
    }



    /**
     * Attach a {@link TerminalSession} to this view.
     *
     * @param session The {@link TerminalSession} this view will be displaying.
     */
    public boolean attachSession(TerminalSession session) {
        if (session == mTermSession) return false;

        mTermSession = session;
        mEmulator = null;
        mCombiningAccent = 0;
        mKittyKeyStates.clear();
        resetSynchronizedOutput();

        // The emulator's cached value will be read in `updateSize()` when emulator is set.
        setTopRow(0, false);

        updateSize();

        // Wait with enabling the scrollbar until we have a terminal to get scroll position from.
        setVerticalScrollBarEnabled(true);

        return true;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        // Ensure that inputType is only set if TerminalView is selected view with the keyboard and
        // an alternate view is not selected, like an EditText. This is necessary if an activity is
        // initially started with the alternate view or if activity is returned to from another app
        // and the alternate view was the one selected the last time.
        if (mClient.isTerminalViewSelected()) {
            if (mClient.shouldEnforceCharBasedInput()) {
                // Some keyboards seems do not reset the internal state on TYPE_NULL.
                // Affects mostly Samsung stock keyboards.
                // https://github.com/termux/termux-app/issues/686
                // However, this is not a valid value as per AOSP since `InputType.TYPE_CLASS_*` is
                // not set and it logs a warning:
                // W/InputAttributes: Unexpected input class: inputType=0x00080090 imeOptions=0x02000000
                // https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:packages/inputmethods/LatinIME/java/src/com/android/inputmethod/latin/InputAttributes.java;l=79
                outAttrs.inputType = InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            } else {
                // Using InputType.NULL is the most correct input type and avoids issues with other hacks.
                //
                // Previous keyboard issues:
                // https://github.com/termux/termux-packages/issues/25
                // https://github.com/termux/termux-app/issues/87.
                // https://github.com/termux/termux-app/issues/126.
                // https://github.com/termux/termux-app/issues/137 (japanese chars and TYPE_NULL).
                outAttrs.inputType = InputType.TYPE_NULL;
            }
        } else {
            // Corresponds to android:inputType="text"
            outAttrs.inputType =  InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_NORMAL;
        }

        // Note that IME_ACTION_NONE cannot be used as that makes it impossible to input newlines using the on-screen
        // keyboard on Android TV (see https://github.com/termux/termux-app/issues/221).
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN;

        return new BaseInputConnection(this, true) {

            @Override
            public boolean finishComposingText() {
                if (TERMINAL_VIEW_KEY_LOGGING_ENABLED) mClient.logInfo(LOG_TAG, "IME: finishComposingText()");
                super.finishComposingText();

                sendTextToTerminal(getEditable());
                getEditable().clear();
                return true;
            }

            @Override
            public boolean commitText(CharSequence text, int newCursorPosition) {
                if (TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
                    mClient.logInfo(LOG_TAG, "IME: commitText(\"" + text + "\", " + newCursorPosition + ")");
                }
                super.commitText(text, newCursorPosition);

                if (mEmulator == null) return true;

                Editable content = getEditable();
                sendTextToTerminal(content);
                content.clear();
                return true;
            }

            @Override
            public boolean deleteSurroundingText(int leftLength, int rightLength) {
                if (TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
                    mClient.logInfo(LOG_TAG, "IME: deleteSurroundingText(" + leftLength + ", " + rightLength + ")");
                }
                // The stock Samsung keyboard with 'Auto check spelling' enabled sends leftLength > 1.
                KeyEvent deleteKey = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL);
                for (int i = 0; i < leftLength; i++) sendKeyEvent(deleteKey);
                return super.deleteSurroundingText(leftLength, rightLength);
            }

            void sendTextToTerminal(CharSequence text) {
                stopTextSelectionMode();
                final int textLengthInChars = text.length();
                for (int i = 0; i < textLengthInChars; i++) {
                    char firstChar = text.charAt(i);
                    int codePoint;
                    if (Character.isHighSurrogate(firstChar)) {
                        if (++i < textLengthInChars) {
                            codePoint = Character.toCodePoint(firstChar, text.charAt(i));
                        } else {
                            // At end of string, with no low surrogate following the high:
                            codePoint = TerminalEmulator.UNICODE_REPLACEMENT_CHAR;
                        }
                    } else {
                        codePoint = firstChar;
                    }

                    // Check onKeyDown() for details.
                    if (mClient.readShiftKey())
                        codePoint = Character.toUpperCase(codePoint);

                    boolean ctrlHeld = false;
                    if (codePoint <= 31 && codePoint != 27) {
                        if (codePoint == '\n') {
                            // The AOSP keyboard and descendants seems to send \n as text when the enter key is pressed,
                            // instead of a key event like most other keyboard apps. A terminal expects \r for the enter
                            // key (although when icrnl is enabled this doesn't make a difference - run 'stty -icrnl' to
                            // check the behaviour).
                            codePoint = '\r';
                        }

                        // E.g. penti keyboard for ctrl input.
                        ctrlHeld = true;
                        switch (codePoint) {
                            case 31:
                                codePoint = '_';
                                break;
                            case 30:
                                codePoint = '^';
                                break;
                            case 29:
                                codePoint = ']';
                                break;
                            case 28:
                                codePoint = '\\';
                                break;
                            default:
                                codePoint += 96;
                                break;
                        }
                    }

                    inputCodePoint(KEY_EVENT_SOURCE_SOFT_KEYBOARD, codePoint, ctrlHeld, false);
                }
            }

        };
    }

    @Override
    protected int computeVerticalScrollRange() {
        return mEmulator == null ? 1 : mEmulator.getScreen().getActiveRows();
    }

    @Override
    protected int computeVerticalScrollExtent() {
        return mEmulator == null ? 1 : mEmulator.mRows;
    }

    @Override
    protected int computeVerticalScrollOffset() {
        return mEmulator == null ? 1 : mEmulator.getScreen().getActiveRows() + mTopRow - mEmulator.mRows;
    }

    public void onScreenUpdated() {
        onScreenUpdated(false);
    }

    public void onScreenUpdated(boolean skipScrolling) {
        if (mEmulator == null) return;

        final boolean synchronizedOutput = mEmulator.isSynchronizedOutputEnabled();
        if (synchronizedOutput != mSynchronizedOutputActive) {
            mSynchronizedOutputActive = synchronizedOutput;
            // Re-enabling synchronized output starts a new frame, so re-arm the hold.
            mSynchronizedOutputExpired = false;
        }

        boolean alternateBufferActive = mEmulator.isAlternateBufferActive();
        if (alternateBufferActive != mLastAlternateBufferActive) {
            mLastAlternateBufferActive = alternateBufferActive;
            mScroller.forceFinished(true);
            mScrollRemainder = 0f;
            setTopRow(0);
            mSmoothCursorSnapNext = true;
        }

        if (mEmulator.mScreenCleared) {
            mEmulator.mScreenCleared = false;
            mSmoothCursorSnapNext = true;
        }

        int rowsInHistory = mEmulator.getScreen().getActiveTranscriptRows();
        if (mTopRow < -rowsInHistory) setTopRow(-rowsInHistory);

        if (isSelectingText() || mEmulator.isAutoScrollDisabled()) {
            // Do not scroll when selecting text.
            int rowShift = mEmulator.getScrollCounter();
            if (-mTopRow + rowShift > rowsInHistory) {
                // .. unless we're hitting the end of history transcript, in which
                // case we abort text selection and scroll to end.
                if (isSelectingText())
                    stopTextSelectionMode();

                if (mEmulator.isAutoScrollDisabled()) {
                    setTopRow(-rowsInHistory);
                    skipScrolling = true;
                }
            } else {
                skipScrolling = true;
                setTopRow(mTopRow - rowShift);
                decrementYTextSelectionCursors(rowShift);
            }
        }

        if (!skipScrolling && mTopRow != 0) {
            // Scroll down if not already there.
            if (mTopRow < -3) {
                // Awaken scroll bars only if scrolling a noticeable amount
                // - we do not want visible scroll bars during normal typing
                // of one row at a time.
                awakenScrollBars();
            }
            setTopRow(0);
        }

        mEmulator.clearScrollCounter();

        invalidate();
        if (mAccessibilityEnabled) setContentDescription(getText());
    }

    /** This must be called by the hosting activity in {@link Activity#onContextMenuClosed(Menu)}
     * when context menu for the {@link TerminalView} is started by
     * {@link TextSelectionCursorController#ACTION_MORE} is closed. */
    public void onContextMenuClosed(Menu menu) {
        // Unset the stored text since it shouldn't be used anymore and should be cleared from memory
        unsetStoredSelectedText();
    }

    /**
     * Sets the text size, which in turn sets the number of rows and columns.
     *
     * @param textSize the new font size, in density-independent pixels.
     */
    public void setTextSize(int textSize) {
        mRenderer = new TerminalRenderer(textSize, mRenderer == null ? Typeface.MONOSPACE : mRenderer.mTypeface,
            mRenderer == null ? null : mRenderer.mBoldTypeface,
            mRenderer == null ? null : mRenderer.mItalicTypeface,
            mRenderer == null ? null : mRenderer.mBoldItalicTypeface);
        resetSmoothCursorTarget();
        updateSize();
        invalidate();
    }

    public void setTypeface(Typeface newTypeface) {
        setTypeface(newTypeface, null, null, null);
    }

    public void setTypeface(Typeface newTypeface, @Nullable Typeface newItalicTypeface) {
        setTypeface(newTypeface, null, newItalicTypeface, null);
    }

    /** Set the normal typeface and optional dedicated bold, italic and bold italic typefaces. */
    public void setTypeface(Typeface newTypeface, @Nullable Typeface newBoldTypeface,
                            @Nullable Typeface newItalicTypeface, @Nullable Typeface newBoldItalicTypeface) {
        mRenderer = new TerminalRenderer(mRenderer.mTextSize, newTypeface, newBoldTypeface,
            newItalicTypeface, newBoldItalicTypeface);
        resetSmoothCursorTarget();
        updateSize();
        invalidate();
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public boolean isOpaque() {
        return true;
    }

    /**
     * Get the zero indexed column and row of the terminal view for the
     * position of the event.
     *
     * @param event The event with the position to get the column and row for.
     * @param relativeToScroll If true the column number will take the scroll
     * position into account. E.g. if scrolled 3 lines up and the event
     * position is in the top left, column will be -3 if relativeToScroll is
     * true and 0 if relativeToScroll is false.
     * @return Array with the column and row.
     */
    public int[] getColumnAndRow(MotionEvent event, boolean relativeToScroll) {
        int column = (int) (event.getX() / mRenderer.mFontWidth);
        int row = (int) ((event.getY() - mRenderer.mFontLineSpacingAndAscent) / mRenderer.mFontLineSpacing);
        if (relativeToScroll) {
            row += mTopRow;
        }
        return new int[] { column, row };
    }

    /** Send a single mouse event code to the terminal. */
    void sendMouseEventCode(MotionEvent e, int button, boolean pressed) {
        int[] columnAndRow = getColumnAndRow(e, false);
        int x = columnAndRow[0] + 1;
        int y = columnAndRow[1] + 1;
        if (pressed && (button == TerminalEmulator.MOUSE_WHEELDOWN_BUTTON || button == TerminalEmulator.MOUSE_WHEELUP_BUTTON)) {
            if (mMouseStartDownTime == e.getDownTime()) {
                x = mMouseScrollStartX;
                y = mMouseScrollStartY;
            } else {
                mMouseStartDownTime = e.getDownTime();
                mMouseScrollStartX = x;
                mMouseScrollStartY = y;
            }
        }
        mEmulator.sendMouseEvent(button, x, y, pressed);
    }

    /** Perform a scroll, either from dragging the screen or by scrolling a mouse wheel. */
    void doScroll(MotionEvent event, int rowsDown) {
        boolean up = rowsDown < 0;
        int amount = Math.abs(rowsDown);
        for (int i = 0; i < amount; i++) {
            if (mEmulator.isMouseTrackingActive()) {
                sendMouseEventCode(event, up ? TerminalEmulator.MOUSE_WHEELUP_BUTTON : TerminalEmulator.MOUSE_WHEELDOWN_BUTTON, true);
            } else if (mEmulator.isAlternateBufferActive()) {
                // Send up and down key events for scrolling, which is what some terminals do to make scroll work in
                // e.g. less, which shifts to the alt screen without mouse handling.
                handleKeyCode(up ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN, 0);
            } else {
                int targetRow = Math.min(0, Math.max(-(mEmulator.getScreen().getActiveTranscriptRows()), mTopRow + (up ? -1 : 1)));
                setTopRow(targetRow);
                if (!awakenScrollBars()) invalidate();
            }
        }
    }

    /** Overriding {@link View#onGenericMotionEvent(MotionEvent)}. */
    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        if (mEmulator != null && event.isFromSource(InputDevice.SOURCE_MOUSE) && event.getAction() == MotionEvent.ACTION_SCROLL) {
            // Handle mouse wheel scrolling.
            boolean up = event.getAxisValue(MotionEvent.AXIS_VSCROLL) > 0.0f;
            doScroll(event, up ? -3 : 3);
            return true;
        }
        return false;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    @TargetApi(23)
    public boolean onTouchEvent(MotionEvent event) {
        if (mEmulator == null) return true;
        final int action = event.getAction();

        if (isSelectingText()) {
            updateFloatingToolbarVisibility(event);
            mGestureRecognizer.onTouchEvent(event);
            return true;
        } else if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            if (event.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) {
                if (action == MotionEvent.ACTION_DOWN) showContextMenu();
                return true;
            } else if (event.isButtonPressed(MotionEvent.BUTTON_TERTIARY)) {
                ClipboardManager clipboardManager = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
                ClipData clipData = clipboardManager.getPrimaryClip();
                if (clipData != null) {
                    ClipData.Item clipItem = clipData.getItemAt(0);
                    if (clipItem != null) {
                        CharSequence text = clipItem.coerceToText(getContext());
                        if (!TextUtils.isEmpty(text)) mEmulator.paste(text.toString());
                    }
                }
            } else if (mEmulator.isMouseTrackingActive()) { // BUTTON_PRIMARY.
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                    case MotionEvent.ACTION_UP:
                        sendMouseEventCode(event, TerminalEmulator.MOUSE_LEFT_BUTTON, event.getAction() == MotionEvent.ACTION_DOWN);
                        break;
                    case MotionEvent.ACTION_MOVE:
                        sendMouseEventCode(event, TerminalEmulator.MOUSE_LEFT_BUTTON_MOVED, true);
                        break;
                }
            }
        }

        mGestureRecognizer.onTouchEvent(event);
        return true;
    }

    @Override
    public boolean onKeyPreIme(int keyCode, KeyEvent event) {
        if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
            mClient.logInfo(LOG_TAG, "onKeyPreIme(keyCode=" + keyCode + ", event=" + event + ")");
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            cancelRequestAutoFill();
            if (isSelectingText()) {
                stopTextSelectionMode();
                return true;
            } else if (mClient.shouldBackButtonBeMappedToEscape()) {
                // Intercept back button to treat it as escape:
                switch (event.getAction()) {
                    case KeyEvent.ACTION_DOWN:
                        return onKeyDown(keyCode, event);
                    case KeyEvent.ACTION_UP:
                        return onKeyUp(keyCode, event);
                }
            }
        } else if (mClient.shouldUseCtrlSpaceWorkaround() &&
                   keyCode == KeyEvent.KEYCODE_SPACE && event.isCtrlPressed()) {
            /* ctrl+space does not work on some ROMs without this workaround.
               However, this breaks it on devices where it works out of the box. */
            return onKeyDown(keyCode, event);
        }
        return super.onKeyPreIme(keyCode, event);
    }

    /**
     * Key presses in software keyboards will generally NOT trigger this listener, although some
     * may elect to do so in some situations. Do not rely on this to catch software key presses.
     * Gboard calls this when shouldEnforceCharBasedInput() is disabled (InputType.TYPE_NULL) instead
     * of calling commitText(), with deviceId=-1. However, Hacker's Keyboard, OpenBoard, LG Keyboard
     * call commitText().
     *
     * This function may also be called directly without android calling it, like by
     * `TerminalExtraKeys` which generates a KeyEvent manually which uses {@link KeyCharacterMap#VIRTUAL_KEYBOARD}
     * as the device (deviceId=-1), as does Gboard. That would normally use mappings defined in
     * `/system/usr/keychars/Virtual.kcm`. You can run `dumpsys input` to find the `KeyCharacterMapFile`
     * used by virtual keyboard or hardware keyboard. Note that virtual keyboard device is not the
     * same as software keyboard, like Gboard, etc. Its a fake device used for generating events and
     * for testing.
     *
     * We handle shift key in `commitText()` to convert codepoint to uppercase case there with a
     * call to {@link Character#toUpperCase(int)}, but here we instead rely on getUnicodeChar() for
     * conversion of keyCode, for both hardware keyboard shift key (via effectiveMetaState) and
     * `mClient.readShiftKey()`, based on value in kcm files.
     * This may result in different behaviour depending on keyboard and android kcm files set for the
     * InputDevice for the event passed to this function. This will likely be an issue for non-english
     * languages since `Virtual.kcm` in english only by default or at least in AOSP. For both hardware
     * shift key (via effectiveMetaState) and `mClient.readShiftKey()`, `getUnicodeChar()` is used
     * for shift specific behaviour which usually is to uppercase.
     *
     * For fn key on hardware keyboard, android checks kcm files for hardware keyboards, which is
     * `Generic.kcm` by default, unless a vendor specific one is defined. The event passed will have
     * {@link KeyEvent#META_FUNCTION_ON} set. If the kcm file only defines a single character or unicode
     * code point `\\uxxxx`, then only one event is passed with that value. However, if kcm defines
     * a `fallback` key for fn or others, like `key DPAD_UP { ... fn: fallback PAGE_UP }`, then
     * android will first pass an event with original key `DPAD_UP` and {@link KeyEvent#META_FUNCTION_ON}
     * set. But this function will not consume it and android will pass another event with `PAGE_UP`
     * and {@link KeyEvent#META_FUNCTION_ON} not set, which will be consumed.
     *
     * Now there are some other issues as well, firstly ctrl and alt flags are not passed to
     * `getUnicodeChar()`, so modified key values in kcm are not used. Secondly, if the kcm file
     * for other modifiers like shift or fn define a non-alphabet, like { fn: '\u0015' } to act as
     * DPAD_LEFT, the `getUnicodeChar()` will correctly return `21` as the code point but action will
     * not happen because the `handleKeyCode()` function that transforms DPAD_LEFT to `\033[D`
     * escape sequence for the terminal to perform the left action would not be called since its
     * called before `getUnicodeChar()` and terminal will instead get `21 0x15 Negative Acknowledgement`.
     * The solution to such issues is calling `getUnicodeChar()` before the call to `handleKeyCode()`
     * if user has defined a custom kcm file, like done in POC mentioned in #2237. Note that
     * Hacker's Keyboard calls `commitText()` so don't test fn/shift with it for this function.
     * https://github.com/termux/termux-app/pull/2237
     * https://github.com/agnostic-apollo/termux-app/blob/terminal-code-point-custom-mapping/terminal-view/src/main/java/com/termux/view/TerminalView.java
     *
     * Key Character Map (kcm) and Key Layout (kl) files info:
     * https://source.android.com/devices/input/key-character-map-files
     * https://source.android.com/devices/input/key-layout-files
     * https://source.android.com/devices/input/keyboard-devices
     * AOSP kcm and kl files:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/data/keyboards
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/packages/InputDevices/res/raw
     *
     * KeyCodes:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/core/java/android/view/KeyEvent.java
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/native/include/android/keycodes.h
     *
     * `dumpsys input`:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/services/inputflinger/reader/EventHub.cpp;l=1917
     *
     * Loading of keymap:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/services/inputflinger/reader/EventHub.cpp;l=1644
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/Keyboard.cpp;l=41
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/InputDevice.cpp
     * OVERLAY keymaps for hardware keyboards may be combined as well:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/KeyCharacterMap.cpp;l=165
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/KeyCharacterMap.cpp;l=831
     *
     * Parse kcm file:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/KeyCharacterMap.cpp;l=727
     * Parse key value:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/KeyCharacterMap.cpp;l=981
     *
     * `KeyEvent.getUnicodeChar()`
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/core/java/android/view/KeyEvent.java;l=2716
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/base/core/java/android/view/KeyCharacterMap.java;l=368
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/core/jni/android_view_KeyCharacterMap.cpp;l=117
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/native/libs/input/KeyCharacterMap.cpp;l=231
     *
     * Keyboard layouts advertised by applications, like for hardware keyboards via #ACTION_QUERY_KEYBOARD_LAYOUTS
     * Config is stored in `/data/system/input-manager-state.xml`
     * https://github.com/ris58h/custom-keyboard-layout
     * Loading from apps:
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/base/services/core/java/com/android/server/input/InputManagerService.java;l=1221
     * Set:
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/core/java/android/hardware/input/InputManager.java;l=89
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/core/java/android/hardware/input/InputManager.java;l=543
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:packages/apps/Settings/src/com/android/settings/inputmethod/KeyboardLayoutDialogFragment.java;l=167
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/base/services/core/java/com/android/server/input/InputManagerService.java;l=1385
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/base/services/core/java/com/android/server/input/PersistentDataStore.java
     * Get overlay keyboard layout
     * https://cs.android.com/android/platform/superproject/+/master:frameworks/base/services/core/java/com/android/server/input/InputManagerService.java;l=2158
     * https://cs.android.com/android/platform/superproject/+/android-11.0.0_r40:frameworks/base/services/core/jni/com_android_server_input_InputManagerService.cpp;l=616
     */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
            mClient.logInfo(LOG_TAG, "onKeyDown(keyCode=" + keyCode + ", isSystem()=" + event.isSystem() + ", event=" + event + ")");
        if (mEmulator == null) return true;
        if (isSelectingText()) {
            stopTextSelectionMode();
        }

        if (mClient.onKeyDown(keyCode, event, mTermSession)) {
            invalidate();
            return true;
        } else if (event.isSystem() && (!mClient.shouldBackButtonBeMappedToEscape() || keyCode != KeyEvent.KEYCODE_BACK)) {
            return super.onKeyDown(keyCode, event);
        } else if (event.getAction() == KeyEvent.ACTION_MULTIPLE && keyCode == KeyEvent.KEYCODE_UNKNOWN) {
            mTermSession.write(event.getCharacters());
            return true;
        } else if (keyCode == KeyEvent.KEYCODE_LANGUAGE_SWITCH) {
            return super.onKeyDown(keyCode, event);
        }

        final int metaState = event.getMetaState();
        final boolean controlDown = event.isCtrlPressed() || mClient.readControlKey();
        final boolean leftAltDown = (metaState & KeyEvent.META_ALT_LEFT_ON) != 0 || mClient.readAltKey();
        final boolean shiftDown = event.isShiftPressed() || mClient.readShiftKey();
        final boolean rightAltDownFromEvent = (metaState & KeyEvent.META_ALT_RIGHT_ON) != 0;

        int keyMod = 0;
        if (controlDown) keyMod |= KeyHandler.KEYMOD_CTRL;
        if (event.isAltPressed() || leftAltDown) keyMod |= KeyHandler.KEYMOD_ALT;
        if (shiftDown) keyMod |= KeyHandler.KEYMOD_SHIFT;
        if (event.isNumLockOn()) keyMod |= KeyHandler.KEYMOD_NUM_LOCK;
        // https://github.com/termux/termux-app/issues/731
        if (!event.isFunctionPressed() && handleKeyCode(keyCode, keyMod,
            event.getRepeatCount() > 0 ? 2 : 1, event)) {
            if (TERMINAL_VIEW_KEY_LOGGING_ENABLED) mClient.logInfo(LOG_TAG, "handleKeyCode() took key event");
            return true;
        }

        // Clear Ctrl since we handle that ourselves:
        int bitsToClear = KeyEvent.META_CTRL_MASK;
        if (rightAltDownFromEvent) {
            // Let right Alt/Alt Gr be used to compose characters.
        } else {
            // Use left alt to send to terminal (e.g. Left Alt+B to jump back a word), so remove:
            bitsToClear |= KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
        }
        int effectiveMetaState = event.getMetaState() & ~bitsToClear;

        if (shiftDown) effectiveMetaState |= KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
        if (mClient.readFnKey()) effectiveMetaState |= KeyEvent.META_FUNCTION_ON;

        int result = event.getUnicodeChar(effectiveMetaState);
        if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
            mClient.logInfo(LOG_TAG, "KeyEvent#getUnicodeChar(" + effectiveMetaState + ") returned: " + result);
        if (result == 0) {
            return false;
        }

        int oldCombiningAccent = mCombiningAccent;
        if ((result & KeyCharacterMap.COMBINING_ACCENT) != 0) {
            // If entered combining accent previously, write it out:
            if (mCombiningAccent != 0)
                inputCodePoint(event.getDeviceId(), mCombiningAccent, controlDown, leftAltDown);
            mCombiningAccent = result & KeyCharacterMap.COMBINING_ACCENT_MASK;
        } else {
            if (mCombiningAccent != 0) {
                int combinedChar = KeyCharacterMap.getDeadChar(mCombiningAccent, result);
                if (combinedChar > 0) result = combinedChar;
                mCombiningAccent = 0;
            }
            if (!sendKittyKeyEvent(keyCode, getKittyCodePoint(event, result, effectiveMetaState),
                result, controlDown, leftAltDown, shiftDown, event.getRepeatCount() > 0 ? 2 : 1, event)) {
                inputCodePoint(event.getDeviceId(), result, controlDown, leftAltDown);
            }
        }

        if (mCombiningAccent != oldCombiningAccent) invalidate();

        return true;
    }

    /**
     * The kitty keyboard protocol always reports the unshifted key code point, with shift and
     * caps lock only encoded in the modifier bits. So shift+a is reported as {@code 97;2u}, and
     * the shifted {@code A} is only sent as an alternate key or as associated text.
     */
    private int getKittyCodePoint(KeyEvent event, int codePoint, int effectiveMetaState) {
        final int baseState = effectiveMetaState
            & ~(KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON | KeyEvent.META_SHIFT_RIGHT_ON
                | KeyEvent.META_CAPS_LOCK_ON);
        final int unshifted = event.getUnicodeChar(baseState);
        if (unshifted <= 0 || (unshifted & KeyCharacterMap.COMBINING_ACCENT) != 0) return codePoint;
        return unshifted;
    }

    /**
     * Report a key with the kitty keyboard protocol when the running application asked for it.
     * <p>
     * The disambiguate flag (1) only reports ambiguous keys, while the report all keys flag (8)
     * reports every key as an escape code. The event type is only added when the application also
     * requested event types (flag 2). Flags 4 and 16 add the shifted alternate key and the text
     * produced by the key.
     *
     * @param textCodePoint The code point the key produces, before the base code point conversion.
     * @param eventType     1 for press, 2 for repeat, 3 for release.
     * @return Whether the key was reported and must not be sent through the legacy path.
     */
    private boolean sendKittyKeyEvent(int keyCode, int codePoint, int textCodePoint, boolean controlDown,
                                      boolean altDown, boolean shiftDown, int eventType, KeyEvent event) {
        if (mEmulator == null || mTermSession == null || codePoint <= 0) return false;
        // Fn shortcuts on the extra keys toolbar are consumed by the client, not sent to the shell.
        if (mClient.readFnKey()) return false;

        final int flags = mEmulator.getKittyKeyboardFlags();
        if (flags == 0) return false;

        final boolean reportAllKeys = (flags & 8) != 0;
        final boolean disambiguate = (flags & 1) != 0;

        int modifiers = 1; // The kitty protocol encodes "no modifiers" as 1.
        if (shiftDown) modifiers += 1;
        if (altDown) modifiers += 2;
        if (controlDown) modifiers += 4;

        // Shift alone still produces normal text, only control or alt make a key ambiguous.
        final boolean ambiguous = ((modifiers - 1) & ~1) != 0 || codePoint < 32;
        if (!reportAllKeys && !(disambiguate && ambiguous)) return false;

        if (event != null && event.isMetaPressed()) modifiers += 8;
        if (reportAllKeys) modifiers = addKittyLockModifiers(modifiers, event);

        String alternate = "";
        if ((flags & 4) != 0 && shiftDown && textCodePoint > 0 && textCodePoint != codePoint)
            alternate = ":" + textCodePoint;

        // Associated text is only defined together with the report all keys enhancement.
        String text = "";
        if (reportAllKeys && (flags & 16) != 0 && isKittyTextCodePoint(textCodePoint))
            text = ";" + textCodePoint;

        sendKittySequence(keyCode, codePoint, alternate, modifiers, text, 'u', eventType);
        return true;
    }

    /**
     * Report a functional key (arrows, function keys, keypad) with the kitty keyboard protocol.
     * <p>
     * Enter, Tab and Backspace keep their legacy bytes when only disambiguate (flag 1) is active,
     * so that {@code reset} still works, and are only reported as escape codes with flag 8.
     */
    private boolean sendKittyFunctionalKey(int keyCode, int keyMod, int eventType, KeyEvent event) {
        if (mEmulator == null || mTermSession == null) return false;
        if (mClient.readFnKey()) return false;

        final int flags = mEmulator.getKittyKeyboardFlags();
        if (flags == 0) return false;

        final long packed = kittyFunctionalKey(keyCode);
        if (packed == -1) return false;

        final boolean reportAllKeys = (flags & 8) != 0;
        // Modifier keys are only reported when every key is reported.
        if (isKittyModifierKey(keyCode) && !reportAllKeys) return false;
        if (!reportAllKeys) {
            // Enter, Tab and Backspace (C0 keys) are exempt from the disambiguate enhancement.
            if ((flags & 1) == 0) return false;
            if (keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_TAB || keyCode == KeyEvent.KEYCODE_DEL) return false;
        }
        // Keypad digits only exist as such while Num Lock is on, otherwise they are navigation keys.
        if (isKittyNumpadDigit(keyCode) && (keyMod & KeyHandler.KEYMOD_NUM_LOCK) == 0) return false;

        int modifiers = 1;
        if ((keyMod & KeyHandler.KEYMOD_SHIFT) != 0) modifiers += 1;
        if ((keyMod & KeyHandler.KEYMOD_ALT) != 0) modifiers += 2;
        if ((keyMod & KeyHandler.KEYMOD_CTRL) != 0) modifiers += 4;
        if (event != null && event.isMetaPressed()) modifiers += 8;
        if (reportAllKeys) modifiers = addKittyLockModifiers(modifiers, event);

        sendKittySequence(keyCode, (int) (packed >> 8), "", modifiers, "",
            (char) (packed & 0xFF), eventType);
        return true;
    }

    /**
     * Emit a kitty sequence and remember it so a matching release can be reported.
     * <p>
     * The canonical form omits the parameters when there are no modifiers, event types, alternate
     * keys or text, which keeps unmodified arrows as {@code CSI A} and inserts as {@code CSI 2~}.
     */
    private void sendKittySequence(int keyCode, int number, String alternate, int modifiers,
                                   String text, char finalChar, int eventType) {
        final boolean reportEventTypes = (mEmulator.getKittyKeyboardFlags() & 2) != 0;
        final boolean letterForm = finalChar != 'u' && finalChar != '~';
        final boolean needModifierField = modifiers != 1 || reportEventTypes || !text.isEmpty();

        final StringBuilder sequence = new StringBuilder("\033[");
        if (!letterForm || needModifierField) sequence.append(number);
        sequence.append(alternate);
        if (needModifierField) {
            sequence.append(';');
            if (modifiers != 1 || reportEventTypes) sequence.append(modifiers);
            if (reportEventTypes) sequence.append(':').append(eventType);
        }
        sequence.append(text).append(finalChar);
        mTermSession.write(sequence.toString());

        // Release and repeat events are only useful when the application asked for event types.
        if (reportEventTypes)
            mKittyKeyStates.put(keyCode, new KittyKeyState(number, alternate, modifiers, finalChar));
        else
            mKittyKeyStates.remove(keyCode);
    }

    /** Report a key release if the press was reported and the application asked for event types. */
    private void sendKittyKeyRelease(int keyCode, KeyEvent event) {
        final KittyKeyState state = mKittyKeyStates.remove(keyCode);
        if (state == null || mEmulator == null || mTermSession == null) return;

        final int flags = mEmulator.getKittyKeyboardFlags();
        if ((flags & 2) == 0) return;

        int modifiers = state.modifiers;
        if (isKittyModifierKey(keyCode) && event != null) {
            modifiers = 1;
            if (event.isShiftPressed()) modifiers += 1;
            if (event.isAltPressed()) modifiers += 2;
            if (event.isCtrlPressed()) modifiers += 4;
            if (event.isMetaPressed()) modifiers += 8;
            if ((flags & 8) != 0) modifiers = addKittyLockModifiers(modifiers, event);
        }
        sendKittySequence(keyCode, state.number, state.alternate, modifiers, "", state.finalChar, 3);
        mKittyKeyStates.remove(keyCode);
    }

    /**
     * Report the release of a key pressed by the extra keys toolbar. Those buttons have no key up
     * event of their own, so the release is sent when the finger is lifted. The stored press state
     * carries the original sequence, so the release always matches its press.
     */
    public void releaseExtraKey(int keyCode) {
        if (mEmulator == null || mTermSession == null) return;
        sendKittyKeyRelease(keyCode, null);
    }

    /** Whether the application asked for kitty keyboard press, repeat and release event types. */
    public boolean isKittyEventTypesEnabled() {
        return mEmulator != null && (mEmulator.getKittyKeyboardFlags() & 2) != 0;
    }


    /** The kitty protocol forbids control codes in the associated text field. */
    private static boolean isKittyTextCodePoint(int codePoint) {
        return codePoint >= 0x20 && !(codePoint >= 0x7F && codePoint <= 0x9F);
    }

    /**
     * Whether text without an associated key must be reported as a kitty text event, which requires
     * both the report all keys and the report associated text enhancements.
     */
    private boolean isKittyTextReportingEnabled() {
        return mEmulator != null && (mEmulator.getKittyKeyboardFlags() & (8 | 16)) == (8 | 16);
    }

    private static int addKittyLockModifiers(int modifiers, KeyEvent event) {
        if (event == null) return modifiers;
        if (event.isCapsLockOn()) modifiers += 64;
        if (event.isNumLockOn()) modifiers += 128;
        return modifiers;
    }

    private static boolean isKittyModifierKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_SHIFT_LEFT:
            case KeyEvent.KEYCODE_SHIFT_RIGHT:
            case KeyEvent.KEYCODE_CTRL_LEFT:
            case KeyEvent.KEYCODE_CTRL_RIGHT:
            case KeyEvent.KEYCODE_ALT_LEFT:
            case KeyEvent.KEYCODE_ALT_RIGHT:
            case KeyEvent.KEYCODE_META_LEFT:
            case KeyEvent.KEYCODE_META_RIGHT:
                return true;
            default:
                return false;
        }
    }

    private static boolean isKittyNumpadDigit(int keyCode) {
        return (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9)
            || keyCode == KeyEvent.KEYCODE_NUMPAD_DOT;
    }

    /**
     * Map an Android key code to the kitty functional key number and final byte, packed as
     * {@code number << 8 | final}. Returns {@code -1} when the key has no functional encoding.
     */
    private static long kittyFunctionalKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_BACK:
                return kittyKey(27, 'u');
            case KeyEvent.KEYCODE_ENTER:
                return kittyKey(13, 'u');
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                return kittyKey(57414, 'u'); // KP_ENTER
            case KeyEvent.KEYCODE_TAB:
                return kittyKey(9, 'u');
            case KeyEvent.KEYCODE_DEL:
                return kittyKey(127, 'u');
            case KeyEvent.KEYCODE_FORWARD_DEL:
                return kittyKey(3, '~');
            case KeyEvent.KEYCODE_INSERT:
                return kittyKey(2, '~');
            case KeyEvent.KEYCODE_PAGE_UP:
                return kittyKey(5, '~');
            case KeyEvent.KEYCODE_PAGE_DOWN:
                return kittyKey(6, '~');
            case KeyEvent.KEYCODE_DPAD_UP:
                return kittyKey(1, 'A');
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return kittyKey(1, 'B');
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return kittyKey(1, 'C');
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return kittyKey(1, 'D');
            case KeyEvent.KEYCODE_MOVE_HOME:
                return kittyKey(1, 'H');
            case KeyEvent.KEYCODE_MOVE_END:
                return kittyKey(1, 'F');
            case KeyEvent.KEYCODE_F1:
                return kittyKey(1, 'P');
            case KeyEvent.KEYCODE_F2:
                return kittyKey(1, 'Q');
            case KeyEvent.KEYCODE_F3:
                return kittyKey(13, '~');
            case KeyEvent.KEYCODE_F4:
                return kittyKey(1, 'S');
            case KeyEvent.KEYCODE_F5:
                return kittyKey(15, '~');
            case KeyEvent.KEYCODE_F6:
                return kittyKey(17, '~');
            case KeyEvent.KEYCODE_F7:
                return kittyKey(18, '~');
            case KeyEvent.KEYCODE_F8:
                return kittyKey(19, '~');
            case KeyEvent.KEYCODE_F9:
                return kittyKey(20, '~');
            case KeyEvent.KEYCODE_F10:
                return kittyKey(21, '~');
            case KeyEvent.KEYCODE_F11:
                return kittyKey(23, '~');
            case KeyEvent.KEYCODE_F12:
                return kittyKey(24, '~');
            case KeyEvent.KEYCODE_SPACE:
                return kittyKey(32, 'u');
            case KeyEvent.KEYCODE_CAPS_LOCK:
                return kittyKey(57358, 'u');
            case KeyEvent.KEYCODE_SCROLL_LOCK:
                return kittyKey(57359, 'u');
            case KeyEvent.KEYCODE_NUM_LOCK:
                return kittyKey(57360, 'u');
            case KeyEvent.KEYCODE_SYSRQ:
                return kittyKey(57361, 'u'); // PRINT_SCREEN
            case KeyEvent.KEYCODE_MENU:
                return kittyKey(57363, 'u');
            case KeyEvent.KEYCODE_NUMPAD_0:
                return kittyKey(57399, 'u');
            case KeyEvent.KEYCODE_NUMPAD_1:
                return kittyKey(57400, 'u');
            case KeyEvent.KEYCODE_NUMPAD_2:
                return kittyKey(57401, 'u');
            case KeyEvent.KEYCODE_NUMPAD_3:
                return kittyKey(57402, 'u');
            case KeyEvent.KEYCODE_NUMPAD_4:
                return kittyKey(57403, 'u');
            case KeyEvent.KEYCODE_NUMPAD_5:
                return kittyKey(57404, 'u');
            case KeyEvent.KEYCODE_NUMPAD_6:
                return kittyKey(57405, 'u');
            case KeyEvent.KEYCODE_NUMPAD_7:
                return kittyKey(57406, 'u');
            case KeyEvent.KEYCODE_NUMPAD_8:
                return kittyKey(57407, 'u');
            case KeyEvent.KEYCODE_NUMPAD_9:
                return kittyKey(57408, 'u');
            case KeyEvent.KEYCODE_NUMPAD_DOT:
                return kittyKey(57409, 'u'); // KP_DECIMAL
            case KeyEvent.KEYCODE_NUMPAD_DIVIDE:
                return kittyKey(57410, 'u');
            case KeyEvent.KEYCODE_NUMPAD_MULTIPLY:
                return kittyKey(57411, 'u');
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT:
                return kittyKey(57412, 'u');
            case KeyEvent.KEYCODE_NUMPAD_ADD:
                return kittyKey(57413, 'u');
            case KeyEvent.KEYCODE_NUMPAD_EQUALS:
                return kittyKey(57415, 'u');
            case KeyEvent.KEYCODE_NUMPAD_COMMA:
                return kittyKey(57416, 'u'); // KP_SEPARATOR
            case KeyEvent.KEYCODE_SHIFT_LEFT:
                return kittyKey(57441, 'u');
            case KeyEvent.KEYCODE_CTRL_LEFT:
                return kittyKey(57442, 'u');
            case KeyEvent.KEYCODE_ALT_LEFT:
                return kittyKey(57443, 'u');
            case KeyEvent.KEYCODE_META_LEFT:
                return kittyKey(57444, 'u');
            case KeyEvent.KEYCODE_SHIFT_RIGHT:
                return kittyKey(57447, 'u');
            case KeyEvent.KEYCODE_CTRL_RIGHT:
                return kittyKey(57448, 'u');
            case KeyEvent.KEYCODE_ALT_RIGHT:
                return kittyKey(57449, 'u');
            case KeyEvent.KEYCODE_META_RIGHT:
                return kittyKey(57450, 'u');
            default:
                return -1;
        }
    }

    private static long kittyKey(int number, char finalChar) {
        return ((long) number << 8) | finalChar;
    }

    public void inputCodePoint(int eventSource, int codePoint, boolean controlDownFromEvent, boolean leftAltDownFromEvent) {
        if (TERMINAL_VIEW_KEY_LOGGING_ENABLED) {
            mClient.logInfo(LOG_TAG, "inputCodePoint(eventSource=" + eventSource + ", codePoint=" + codePoint + ", controlDownFromEvent=" + controlDownFromEvent + ", leftAltDownFromEvent="
                + leftAltDownFromEvent + ")");
        }

        if (mTermSession == null) return;

        // Ensure cursor is shown when a key is pressed down like long hold on (arrow) keys
        if (mEmulator != null)
            mEmulator.setCursorBlinkState(true);

        final boolean controlDown = controlDownFromEvent || mClient.readControlKey();
        final boolean altDown = leftAltDownFromEvent || mClient.readAltKey();

        if (mClient.onCodePoint(codePoint, controlDown, mTermSession)) return;

        if (controlDown) {
            if (codePoint >= 'a' && codePoint <= 'z') {
                codePoint = codePoint - 'a' + 1;
            } else if (codePoint >= 'A' && codePoint <= 'Z') {
                codePoint = codePoint - 'A' + 1;
            } else if (codePoint == ' ' || codePoint == '2') {
                codePoint = 0;
            } else if (codePoint == '[' || codePoint == '3') {
                codePoint = 27; // ^[ (Esc)
            } else if (codePoint == '\\' || codePoint == '4') {
                codePoint = 28;
            } else if (codePoint == ']' || codePoint == '5') {
                codePoint = 29;
            } else if (codePoint == '^' || codePoint == '6') {
                codePoint = 30; // control-^
            } else if (codePoint == '_' || codePoint == '7' || codePoint == '/') {
                // "Ctrl-/ sends 0x1f which is equivalent of Ctrl-_ since the days of VT102"
                // - http://apple.stackexchange.com/questions/24261/how-do-i-send-c-that-is-control-slash-to-the-terminal
                codePoint = 31;
            } else if (codePoint == '8') {
                codePoint = 127; // DEL
            }
        }

        if (codePoint > -1) {
            // If not virtual or soft keyboard.
            if (eventSource > KEY_EVENT_SOURCE_SOFT_KEYBOARD) {
                // Work around bluetooth keyboards sending funny unicode characters instead
                // of the more normal ones from ASCII that terminal programs expect - the
                // desire to input the original characters should be low.
                switch (codePoint) {
                    case 0x02DC: // SMALL TILDE.
                        codePoint = 0x007E; // TILDE (~).
                        break;
                    case 0x02CB: // MODIFIER LETTER GRAVE ACCENT.
                        codePoint = 0x0060; // GRAVE ACCENT (`).
                        break;
                    case 0x02C6: // MODIFIER LETTER CIRCUMFLEX ACCENT.
                        codePoint = 0x005E; // CIRCUMFLEX ACCENT (^).
                        break;
                }
            }

            // Kitty text events carry text that has no key associated with it, like IME output and
            // text from the extra keys toolbar. The key number 0 marks a pure text event.
            if (!controlDown && !altDown && isKittyTextReportingEnabled()
                && isKittyTextCodePoint(codePoint)) {
                mTermSession.write("\033[0;;" + codePoint + "u");
                return;
            }

            // If left alt, send escape before the code point to make e.g. Alt+B and Alt+F work in readline:
            mTermSession.writeCodePoint(altDown, codePoint);
        }
    }

    /** Input the specified keyCode if applicable and return if the input was consumed. */
    public boolean handleKeyCode(int keyCode, int keyMod) {
        return handleKeyCode(keyCode, keyMod, 1, null);
    }

    private boolean handleKeyCode(int keyCode, int keyMod, int eventType, KeyEvent event) {
        // Ensure cursor is shown when a key is pressed down like long hold on (arrow) keys
        if (mEmulator != null)
            mEmulator.setCursorBlinkState(true);

        if (handleKeyCodeAction(keyCode, keyMod))
            return true;

        if (sendKittyFunctionalKey(keyCode, keyMod, eventType, event))
            return true;

        TerminalEmulator term = mTermSession.getEmulator();
        String code = KeyHandler.getCode(keyCode, keyMod, term.isCursorKeysApplicationMode(), term.isKeypadApplicationMode());
        if (code == null) return false;
        mTermSession.write(code);
        return true;
    }

    public boolean handleKeyCodeAction(int keyCode, int keyMod) {
        boolean shiftDown = (keyMod & KeyHandler.KEYMOD_SHIFT) != 0;

        switch (keyCode) {
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_PAGE_DOWN:
                // shift+page_up and shift+page_down should scroll scrollback history instead of
                // scrolling command history or changing pages
                if (shiftDown) {
                    long time = SystemClock.uptimeMillis();
                    MotionEvent motionEvent = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, 0, 0, 0);
                    doScroll(motionEvent, keyCode == KeyEvent.KEYCODE_PAGE_UP ? -mEmulator.mRows : mEmulator.mRows);
                    motionEvent.recycle();
                    return true;
                }
        }

       return false;
    }

    /**
     * Called when a key is released in the view.
     *
     * @param keyCode The keycode of the key which was released.
     * @param event   A {@link KeyEvent} describing the event.
     * @return Whether the event was handled.
     */
    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
            mClient.logInfo(LOG_TAG, "onKeyUp(keyCode=" + keyCode + ", event=" + event + ")");

        // Do not return for KEYCODE_BACK and send it to the client since user may be trying
        // to exit the activity.
        if (mEmulator == null && keyCode != KeyEvent.KEYCODE_BACK) return true;

        sendKittyKeyRelease(keyCode, event);

        if (mClient.onKeyUp(keyCode, event)) {
            invalidate();
            return true;
        } else if (event.isSystem()) {
            // Let system key events through.
            return super.onKeyUp(keyCode, event);
        }

        return true;
    }

    /**
     * This is called during layout when the size of this view has changed. If you were just added to the view
     * hierarchy, you're called with the old values of 0.
     */
    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        updateSize();
    }

    /** Check if the terminal size in rows and columns should be updated. */
    public void updateSize() {
        int viewWidth = getWidth() - getPaddingLeft() - getPaddingRight();
        int viewHeight = getHeight() - getPaddingTop() - getPaddingBottom();
        if (viewWidth <= 0 || viewHeight <= 0 || mTermSession == null) return;

        // Set to 80 and 24 if you want to enable vttest.
        int newColumns = Math.max(4, (int) (viewWidth / mRenderer.mFontWidth));
        int newRows = Math.max(4, (viewHeight - mRenderer.mFontLineSpacingAndAscent) / mRenderer.mFontLineSpacing);

        if (mEmulator == null || (newColumns != mEmulator.mColumns || newRows != mEmulator.mRows)) {
            mTermSession.updateSize(newColumns, newRows, (int) mRenderer.getFontWidth(), mRenderer.getFontLineSpacing());
            mEmulator = mTermSession.getEmulator();
            mClient.onEmulatorSet();

            // A resize or session switch is an extreme change, so place the cursor directly.
            resetSmoothCursorTarget();
            mScrollRemainder = 0f;
            if (mEmulator != null)
                mLastAlternateBufferActive = mEmulator.isAlternateBufferActive();

            // Update mTerminalCursorBlinkerRunnable inner class mEmulator on session change
            if (mTerminalCursorBlinkerRunnable != null)
                mTerminalCursorBlinkerRunnable.setEmulator(mEmulator);

            // Restore cached top row value if session/emulator was switched back from a
            // different session or after activity restart. The top row value also needs to be
            // maintained after opening/closing soft keyboard.
            int topRow = 0;
            if (mEmulator != null) {
                int rowsInHistory = mEmulator.getScreen().getActiveTranscriptRows();
                int cachedTopRow = mEmulator.getTopRow();
                if (cachedTopRow >= -rowsInHistory) {
                    topRow = cachedTopRow;
                }
            }
            setTopRow(topRow);

            scrollTo(0, 0);
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (mEmulator == null) {
            canvas.drawColor(0XFF000000);
        } else {
            // render the terminal view and highlight any selected text
            int[] sel = mDefaultSelectors;
            if (mTextSelectionCursorController != null) {
                mTextSelectionCursorController.getSelectors(sel);
            }

            // Fill the toolbar inset with the rows that follow the viewport while scrolled back,
            // so terminal content keeps passing behind the translucent extra keys bar.
            int extraRows = getPaddingBottom() > 0
                ? Math.max(0, getPaddingBottom() / mRenderer.mFontLineSpacing) : 0;
            mRenderer.render(mEmulator, canvas, mTopRow,
                sel[0], sel[1], sel[2], sel[3], !mSmoothCursorEnabled, extraRows);

            if (mSmoothCursorEnabled) {
                if (mBlurCapture) {
                    drawSmoothCursor(canvas);
                } else {
                    boolean targetChanged = updateSmoothCursorTarget(true);
                    // The cursor moved: refresh the blurred panel so it shows the new position.
                    if (targetChanged) notifyInvalidated();
                    drawSmoothCursor(canvas);
                    boolean cursorVisible = mEmulator.isCursorEnabled();
                    if (targetChanged || mSmoothCursorMoving
                        || (cursorVisible && (mSmoothCursorBlinkRate > 0
                            || (mSmoothCursorGlowEnabled && mSmoothCursorGlowPulse)))) {
                        scheduleSmoothCursorFrame();
                    }
                }
            }

            // render the text selection handles
            renderTextSelection();
        }
    }

    public TerminalSession getCurrentSession() {
        return mTermSession;
    }

    private CharSequence getText() {
        return mEmulator.getScreen().getSelectedText(0, mTopRow, mEmulator.mColumns, mTopRow + mEmulator.mRows);
    }

    public int getCursorX(float x) {
        return (int) (x / mRenderer.mFontWidth);
    }

    public int getCursorY(float y) {
        return (int) (((y - 40) / mRenderer.mFontLineSpacing) + mTopRow);
    }

    public int getPointX(int cx) {
        if (cx > mEmulator.mColumns) {
            cx = mEmulator.mColumns;
        }
        return Math.round(cx * mRenderer.mFontWidth);
    }

    public int getPointY(int cy) {
        return Math.round((cy - mTopRow) * mRenderer.mFontLineSpacing);
    }

    /** Top row currently drawn. */
    public float getTopRowFloat() {
        return mTopRow;
    }

    public int getTopRow() {
        return mTopRow;
    }

    public void setTopRow(int topRow) {
        setTopRow(topRow, true);
    }

    public void setTopRow(int topRow, boolean updateEmulator) {
        setTopRowInternal(topRow, updateEmulator);
    }

    private void setTopRowInternal(int topRow, boolean updateEmulator) {
        mTopRow = topRow;
        if (updateEmulator && mEmulator != null) {
            mEmulator.setTopRow(mTopRow);
        }
    }

    /** Pause cursor animations while the activity is not in the foreground. */
    public void setAnimationsPaused(boolean paused) {
        if (mSmoothCursorPaused == paused) return;
        mSmoothCursorPaused = paused;
        if (paused) {
            stopSmoothCursorFrame();
        } else if (mSmoothCursorEnabled) {
            mSmoothCursorLastFrameNanos = 0L;
            scheduleSmoothCursorFrame();
        }
    }

    /**
     * Define functions required for AutoFill API
     */
    @RequiresApi(api = Build.VERSION_CODES.O)
    @Override
    public void autofill(AutofillValue value) {
        if (value.isText()) {
            mTermSession.write(value.getTextValue().toString());
        }

        resetAutoFill();
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    @Override
    public int getAutofillType() {
        return mAutoFillType;
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    @Override
    public String[] getAutofillHints() {
        return mAutoFillHints;
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    @Override
    public AutofillValue getAutofillValue() {
        return AutofillValue.forText("");
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    @Override
    public int getImportantForAutofill() {
        return mAutoFillImportance;
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    private synchronized void resetAutoFill() {
        // Restore none type so that AutoFill UI isn't shown anymore.
        mAutoFillType = AUTOFILL_TYPE_NONE;
        mAutoFillImportance = IMPORTANT_FOR_AUTOFILL_NO;
        mAutoFillHints = new String[0];
    }

    public AutofillManager getAutoFillManagerService() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null;

        try {
            Context context = getContext();
            if (context == null) return null;
            return context.getSystemService(AutofillManager.class);
        } catch (Exception e) {
            mClient.logStackTraceWithMessage(LOG_TAG, "Failed to get AutofillManager service", e);
            return null;
        }
    }

    public boolean isAutoFillEnabled() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false;

        try {
            AutofillManager autofillManager = getAutoFillManagerService();
            return autofillManager != null && autofillManager.isEnabled();
        } catch (Exception e) {
            mClient.logStackTraceWithMessage(LOG_TAG, "Failed to check if Autofill is enabled", e);
            return false;
        }
    }

    public synchronized void requestAutoFillUsername() {
        requestAutoFill(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? new String[]{View.AUTOFILL_HINT_USERNAME} :
                null);
    }

    public synchronized void requestAutoFillPassword() {
        requestAutoFill(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? new String[]{View.AUTOFILL_HINT_PASSWORD} :
            null);
    }

    public synchronized void requestAutoFill(String[] autoFillHints) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        if (autoFillHints == null || autoFillHints.length < 1) return;

        try {
            AutofillManager autofillManager = getAutoFillManagerService();
            if (autofillManager != null && autofillManager.isEnabled()) {
                // Update type that will be returned by `getAutofillType()` so that AutoFill UI is shown.
                mAutoFillType = AUTOFILL_TYPE_TEXT;
                // Update importance that will be returned by `getImportantForAutofill()` so that
                // AutoFill considers the view as important.
                mAutoFillImportance = IMPORTANT_FOR_AUTOFILL_YES;
                // Update hints that will be returned by `getAutofillHints()` for which to show AutoFill UI.
                mAutoFillHints = autoFillHints;
                autofillManager.requestAutofill(this);
            }
        } catch (Exception e) {
            mClient.logStackTraceWithMessage(LOG_TAG, "Failed to request Autofill", e);
        }
    }

    public synchronized void cancelRequestAutoFill() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        if (mAutoFillType == AUTOFILL_TYPE_NONE) return;

        try {
            AutofillManager autofillManager = getAutoFillManagerService();
            if (autofillManager != null && autofillManager.isEnabled()) {
                resetAutoFill();
                autofillManager.cancel();
            }
        } catch (Exception e) {
            mClient.logStackTraceWithMessage(LOG_TAG, "Failed to cancel Autofill request", e);
        }
    }





    /**
     * Forget the cached cursor cell and force the next draw to jump to the current emulator
     * position. Used when the grid geometry changed, since an interrupted animation would
     * otherwise stay frozen between two cells.
     */
    private void resetSmoothCursorTarget() {
        mSmoothCursorTargetValid = false;
        mSmoothCursorMoving = false;
        mSmoothCursorSnapNext = true;
        mSmoothCursorLastRow = -1;
        mSmoothCursorLastCol = -1;
        mSmoothCursorLastStyle = -1;
        mSmoothCursorLastTopRowFloat = Float.NaN;
        mSmoothCursorLastFontWidth = Float.NaN;
        mSmoothCursorLastFontSpacing = -1;
        mSmoothCursorLastFontSpacingAndAscent = -1;
    }

    /** Enable or disable the animated smooth cursor. */
    public void setSmoothCursorEnabled(boolean enabled) {
        if (mSmoothCursorEnabled == enabled) return;

        mSmoothCursorEnabled = enabled;
        mSmoothCursorTargetValid = false;
        mSmoothCursorMoving = false;
        mSmoothCursorSnapNext = false;
        mSmoothCursorLastRow = -1;
        mSmoothCursorLastCol = -1;
        mSmoothCursorLastStyle = -1;
        mSmoothCursorLastTopRowFloat = Float.NaN;
        mSmoothCursorDirtyRect.setEmpty();
        mSmoothCursorCurrentRect.setEmpty();
        mSmoothCursorOldDirtyRect.setEmpty();

        if (!enabled) {
            stopSmoothCursorFrame();
        } else {
            scheduleSmoothCursorFrame();
        }

        invalidate();
    }

    /** Set the cursor body opacity, from 10 to 100 percent. The glow keeps its own intensity. */
    public void setSmoothCursorOpacity(int opacity) {
        int value = Math.min(100, Math.max(10, opacity));
        if (mSmoothCursorOpacity == value) return;
        mSmoothCursorOpacity = value;
        invalidateSmoothCursor();
    }

    /** Set the cursor blink rate in milliseconds. A value of 0 disables blinking. */
    public void setSmoothCursorBlinkRate(int blinkRate) {
        int value = Math.max(0, blinkRate);
        if (mSmoothCursorBlinkRate == value) return;
        mSmoothCursorBlinkRate = value;
        mSmoothCursorBlinkPhase = 0.f;
        mSmoothCursorVisibility = 1.f;
        if (mSmoothCursorEnabled) scheduleSmoothCursorFrame();
        invalidateSmoothCursor();
    }

    /** Enable or disable the cursor glow. */
    public void setSmoothCursorGlowEnabled(boolean enabled) {
        if (mSmoothCursorGlowEnabled == enabled) return;
        mSmoothCursorGlowEnabled = enabled;
        if (mSmoothCursorEnabled) scheduleSmoothCursorFrame();
        invalidateSmoothCursor();
    }

    /** Set the cursor glow intensity from 0 to 100. */
    public void setSmoothCursorGlowIntensity(int intensity) {
        int value = Math.min(100, Math.max(0, intensity));
        if (mSmoothCursorGlowIntensity == value) return;
        mSmoothCursorGlowIntensity = value;
        invalidateSmoothCursor();
    }

    /** Set the cursor glow radius in pixels. */
    public void setSmoothCursorGlowRadius(float radius) {
        float value = Math.max(0.f, radius);
        if (mSmoothCursorGlowRadius == value) return;
        mSmoothCursorGlowRadius = value;
        mSmoothCursorGlowGradient = null;
        invalidateSmoothCursor();
    }

    /** Enable or disable the cursor glow pulse. */
    public void setSmoothCursorGlowPulse(boolean enabled) {
        if (mSmoothCursorGlowPulse == enabled) return;
        mSmoothCursorGlowPulse = enabled;
        if (mSmoothCursorEnabled) scheduleSmoothCursorFrame();
        invalidateSmoothCursor();
    }

    private boolean updateSmoothCursorTarget(boolean animate) {
        if (mEmulator == null || mRenderer == null) {
            boolean hadTarget = mSmoothCursorTargetValid;
            mSmoothCursorTargetValid = false;
            mSmoothCursorMoving = false;
            mSmoothCursorSnapNext = false;
            return hadTarget;
        }

        if (!mEmulator.isCursorEnabled()) {
            // Keep the last visible position so the cursor animates from it when a TUI shows the
            // cursor again instead of jumping to the new position. Show it solid on return. A
            // redraw can hide the cursor while it is still moving (a resize makes the shell hide it
            // and redraw), which would freeze it between two cells, so force a snap next time it
            // becomes visible again.
            mSmoothCursorMoving = false;
            mSmoothCursorBlinkPhase = 0.f;
            mSmoothCursorVisibility = 1.f;
            mSmoothCursorSnapNext = true;
            return false;
        }

        final int row = mEmulator.getCursorRow();
        final int col = mEmulator.getCursorCol();
        final int style = mEmulator.getCursorStyle();
        if (mSmoothCursorTargetValid && !mSmoothCursorSnapNext
            && row == mSmoothCursorLastRow && col == mSmoothCursorLastCol
            && style == mSmoothCursorLastStyle
            && mTopRow == mSmoothCursorLastTopRowFloat
            && mRenderer.mFontWidth == mSmoothCursorLastFontWidth
            && mRenderer.mFontLineSpacing == mSmoothCursorLastFontSpacing
            && mRenderer.mFontLineSpacingAndAscent == mSmoothCursorLastFontSpacingAndAscent) {
            return false;
        }

        computeSmoothCursorTarget(row, col, style);

        final boolean hadTarget = mSmoothCursorTargetValid;
        final float currentCenterX = (mSmoothCursorCorners[0] + mSmoothCursorCorners[2]) * 0.5f;
        final float currentCenterY = (mSmoothCursorCorners[1] + mSmoothCursorCorners[5]) * 0.5f;
        final float targetCenterX = (mSmoothCursorTargets[0] + mSmoothCursorTargets[2]) * 0.5f;
        final float targetCenterY = (mSmoothCursorTargets[1] + mSmoothCursorTargets[5]) * 0.5f;
        final float dx = targetCenterX - currentCenterX;
        final float dy = targetCenterY - currentCenterY;

        boolean snap = !hadTarget || !animate || mSmoothCursorSnapNext;
        mSmoothCursorSnapNext = false;
        if (snap) {
            System.arraycopy(mSmoothCursorTargets, 0, mSmoothCursorCorners, 0, mSmoothCursorCorners.length);
            mSmoothCursorMoving = false;
        } else {
            startSmoothCursorMovement(dx, dy);
        }

        mSmoothCursorLastRow = row;
        mSmoothCursorLastCol = col;
        mSmoothCursorLastStyle = style;
        mSmoothCursorLastTopRowFloat = mTopRow;
        mSmoothCursorLastFontWidth = mRenderer.mFontWidth;
        mSmoothCursorLastFontSpacing = mRenderer.mFontLineSpacing;
        mSmoothCursorLastFontSpacingAndAscent = mRenderer.mFontLineSpacingAndAscent;
        mSmoothCursorTargetValid = true;
        mSmoothCursorBlinkPhase = 0.f;
        mSmoothCursorVisibility = 1.f;
        return true;
    }

    private void computeSmoothCursorTarget(int row, int col, int style) {
        final float fontWidth = mRenderer.mFontWidth;
        final float spacing = mRenderer.mFontLineSpacing;
        final int columns = getCursorCellColumns(row, col);

        float left = col * fontWidth;
        float right = left + columns * fontWidth;
        float top = (row - mTopRow) * spacing + mRenderer.mFontLineSpacingAndAscent;
        float bottom = top + spacing;

        if (style == TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR) {
            right = left + fontWidth / 4.f;
        } else if (style == TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE) {
            top = bottom - spacing / 4.f;
        }

        mSmoothCursorTargets[0] = left;
        mSmoothCursorTargets[1] = top;
        mSmoothCursorTargets[2] = right;
        mSmoothCursorTargets[3] = top;
        mSmoothCursorTargets[4] = right;
        mSmoothCursorTargets[5] = bottom;
        mSmoothCursorTargets[6] = left;
        mSmoothCursorTargets[7] = bottom;
    }

    private void startSmoothCursorMovement(float dx, float dy) {
        final float spacing = mRenderer.mFontLineSpacing;
        final float fontWidth = mRenderer.mFontWidth;
        final boolean shortMove = Math.abs(dy) <= spacing * 0.5f && Math.abs(dx) <= fontWidth * 1.5f;
        final float duration = shortMove ? SMOOTH_CURSOR_SHORT_DURATION_SECONDS : SMOOTH_CURSOR_LONG_DURATION_SECONDS;

        final float targetCenterX = (mSmoothCursorTargets[0] + mSmoothCursorTargets[2]) * 0.5f;
        final float targetCenterY = (mSmoothCursorTargets[1] + mSmoothCursorTargets[5]) * 0.5f;
        final float distance = (float) Math.hypot(dx, dy);

        for (int i = 0; i < 4; i++) {
            float offsetX = mSmoothCursorTargets[i * 2] - targetCenterX;
            float offsetY = mSmoothCursorTargets[i * 2 + 1] - targetCenterY;
            float offsetLength = (float) Math.hypot(offsetX, offsetY);
            float alignment = distance > 0.f && offsetLength > 0.f
                ? (offsetX * dx + offsetY * dy) / (distance * offsetLength) : 0.f;
            float cornerDuration = duration * (1.f - SMOOTH_CURSOR_TRAIL_SIZE * ((alignment + 1.f) * 0.5f));
            mSmoothCursorCornerTaus[i] = Math.max(0.004f, cornerDuration / 3.f);
        }

        mSmoothCursorMoving = true;
    }

    private void onSmoothCursorFrame(long frameTimeNanos) {
        mSmoothCursorFrameScheduled = false;
        if (!mSmoothCursorEnabled || !isAttachedToWindow() || mSmoothCursorPaused || !isShown()) return;
        if (mEmulator == null || !mEmulator.isCursorEnabled()) {
            mSmoothCursorMoving = false;
            mSmoothCursorSnapNext = true;
            return;
        }

        float deltaSeconds = mSmoothCursorLastFrameNanos == 0L ? 1.f / 60.f
            : (frameTimeNanos - mSmoothCursorLastFrameNanos) / 1_000_000_000.f;
        mSmoothCursorLastFrameNanos = frameTimeNanos;
        deltaSeconds = Math.min(0.05f, Math.max(0.f, deltaSeconds));

        updateSmoothCursorTarget(true);

        boolean needsFrame = false;
        if (mSmoothCursorMoving) {
            boolean allSnapped = true;
            for (int i = 0; i < 4; i++) {
                for (int axis = 0; axis < 2; axis++) {
                    int index = i * 2 + axis;
                    float current = mSmoothCursorCorners[index];
                    float target = mSmoothCursorTargets[index];
                    float difference = target - current;
                    if (Math.abs(difference) > SMOOTH_CURSOR_SNAP_DISTANCE_PX) {
                        float factor = 1.f - (float) Math.exp(-deltaSeconds / mSmoothCursorCornerTaus[i]);
                        mSmoothCursorCorners[index] = current + difference * factor;
                        allSnapped = false;
                    } else {
                        mSmoothCursorCorners[index] = target;
                    }
                }
            }

            if (allSnapped) {
                mSmoothCursorMoving = false;
                mSmoothCursorBlinkPhase = 0.f;
            }
            mSmoothCursorVisibility = 1.f;
            needsFrame = true;
        } else if (mSmoothCursorBlinkRate > 0) {
            mSmoothCursorBlinkPhase += deltaSeconds;
            float period = mSmoothCursorBlinkRate * 2.f / 1000.f;
            float wave = 0.5f + 0.5f * (float) Math.cos(2.0 * Math.PI * mSmoothCursorBlinkPhase / period);
            mSmoothCursorVisibility = wave * wave * (3.f - 2.f * wave);
            needsFrame = true;
        } else {
            mSmoothCursorVisibility = 1.f;
        }

        if (mSmoothCursorGlowEnabled && mSmoothCursorGlowPulse) needsFrame = true;

        // The glow pulse is a slow ambient effect, so cap it at roughly 30 fps while the cursor
        // itself is idle to cut CPU and GPU work in half.
        boolean pulseOnlyFrame = !mSmoothCursorMoving && mSmoothCursorBlinkRate <= 0
            && mSmoothCursorGlowEnabled && mSmoothCursorGlowPulse;
        if (pulseOnlyFrame) {
            long now = SystemClock.uptimeMillis();
            if (now - mSmoothCursorLastPulseFrameMillis < SMOOTH_CURSOR_PULSE_FRAME_MILLIS) {
                scheduleSmoothCursorFrame();
                return;
            }
            mSmoothCursorLastPulseFrameMillis = now;
        }

        invalidateSmoothCursor();
        if (needsFrame) scheduleSmoothCursorFrame();
    }

    private void scheduleSmoothCursorFrame() {
        if (mSmoothCursorFrameScheduled || !mSmoothCursorEnabled || mSmoothCursorPaused
            || !isAttachedToWindow()) return;
        mSmoothCursorFrameScheduled = true;
        Choreographer.getInstance().postFrameCallback(mSmoothCursorFrameCallback);
    }

    private void stopSmoothCursorFrame() {
        if (mSmoothCursorFrameScheduled) {
            Choreographer.getInstance().removeFrameCallback(mSmoothCursorFrameCallback);
            mSmoothCursorFrameScheduled = false;
        }
        mSmoothCursorLastFrameNanos = 0L;
    }

    private void invalidateSmoothCursor() {
        if (!mSmoothCursorTargetValid) return;

        updateSmoothCursorBounds();
        mSmoothCursorCurrentRect.set(
            (int) Math.floor(mSmoothCursorBounds.left) - 2,
            (int) Math.floor(mSmoothCursorBounds.top) - 2,
            (int) Math.ceil(mSmoothCursorBounds.right) + 2,
            (int) Math.ceil(mSmoothCursorBounds.bottom) + 2);

        if (mSmoothCursorGlowEnabled && mSmoothCursorGlowRadius > 0.f) {
            float glowExtent = getSmoothCursorGlowExtent();
            mSmoothCursorCurrentRect.union(
                (int) Math.floor(mSmoothCursorBounds.centerX() - glowExtent),
                (int) Math.floor(mSmoothCursorBounds.centerY() - glowExtent),
                (int) Math.ceil(mSmoothCursorBounds.centerX() + glowExtent),
                (int) Math.ceil(mSmoothCursorBounds.centerY() + glowExtent));
        }

        // Erase the previously drawn cursor and draw the new one. Only the two most recent
        // rectangles are invalidated; keeping their union as the previous rectangle made the dirty
        // area grow for the whole session, so every frame eventually repainted a large screen area.
        mSmoothCursorDirtyRect.set(mSmoothCursorCurrentRect);
        mSmoothCursorDirtyRect.union(mSmoothCursorOldDirtyRect);
        mSmoothCursorOldDirtyRect.set(mSmoothCursorCurrentRect);
        invalidate(mSmoothCursorDirtyRect);
    }

    private void updateSmoothCursorBounds() {
        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            float x = mSmoothCursorCorners[i * 2];
            float y = mSmoothCursorCorners[i * 2 + 1];
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
        }
        mSmoothCursorBounds.set(minX, minY, maxX, maxY);
    }

    private void drawSmoothCursor(Canvas canvas) {
        if (!mSmoothCursorTargetValid || mEmulator == null || !mEmulator.isCursorEnabled()) return;
        if (mSmoothCursorVisibility <= 0.01f) return;

        updateSmoothCursorBounds();
        if (mSmoothCursorBounds.bottom < 0f || mSmoothCursorBounds.top > getHeight()) return;

        final int cursorRgb = mEmulator.mColors.getCursorColorOrDefaultWhite() & 0x00ffffff;
        int visibilityAlpha = Math.round(255.f * mSmoothCursorVisibility);
        if (mSmoothCursorGlowEnabled && mSmoothCursorGlowRadius > 0.f)
            drawSmoothCursorGlow(canvas, visibilityAlpha, cursorRgb);

        mSmoothCursorPath.reset();
        mSmoothCursorPath.moveTo(mSmoothCursorCorners[0], mSmoothCursorCorners[1]);
        mSmoothCursorPath.lineTo(mSmoothCursorCorners[2], mSmoothCursorCorners[3]);
        mSmoothCursorPath.lineTo(mSmoothCursorCorners[4], mSmoothCursorCorners[5]);
        mSmoothCursorPath.lineTo(mSmoothCursorCorners[6], mSmoothCursorCorners[7]);
        mSmoothCursorPath.close();

        int bodyAlpha = Math.round(visibilityAlpha * (mSmoothCursorOpacity / 100.f));
        mSmoothCursorPaint.setColor((bodyAlpha << 24) | cursorRgb);
        canvas.drawPath(mSmoothCursorPath, mSmoothCursorPaint);

        float effectiveOpacity = mSmoothCursorVisibility * (mSmoothCursorOpacity / 100.f);
        if (mEmulator.getCursorStyle() == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK
            && !mSmoothCursorMoving && effectiveOpacity >= 0.6f) {
            drawSmoothCursorText(canvas);
        }
    }

    private void drawSmoothCursorGlow(Canvas canvas, int cursorAlpha, int cursorRgb) {
        ensureSmoothCursorGlowGradient(cursorRgb);

        float wave = 0.5f;
        if (mSmoothCursorGlowPulse) {
            long now = SystemClock.uptimeMillis();
            wave = 0.5f + 0.5f * (float) Math.sin(2.0 * Math.PI * (now % 2000L) / 2000.0);
        }

        float radiusScale = mSmoothCursorGlowPulse ? 0.9f + 0.2f * wave : 1.f;
        float intensityScale = mSmoothCursorGlowPulse ? 0.75f + 0.25f * wave : 1.f;
        int alpha = Math.round(150.f * (mSmoothCursorGlowIntensity / 100.f) * intensityScale
            * (cursorAlpha / 255.f));

        if (alpha <= 0) return;

        mSmoothCursorGlowPaint.setAlpha(alpha);
        canvas.save();
        // Keep the glow inside the terminal drawing area, excluding the toolbar inset, so the live
        // blur samples it as terminal content and not as stray color in the padding strip.
        canvas.clipRect(0, 0, getWidth(), getHeight() - getPaddingBottom());
        canvas.translate(mSmoothCursorBounds.centerX(), mSmoothCursorBounds.centerY());
        // Stretch the radial gradient over the cursor shape plus the glow radius, so the halo spreads
        // along the whole bar, underline or block instead of only glowing at its center point.
        float radius = mSmoothCursorGlowRadius;
        float scaleX = (mSmoothCursorBounds.width() * 0.5f + radius) / radius * radiusScale;
        float scaleY = (mSmoothCursorBounds.height() * 0.5f + radius) / radius * radiusScale;
        canvas.scale(scaleX, scaleY);
        canvas.drawCircle(0.f, 0.f, radius, mSmoothCursorGlowPaint);
        canvas.restore();
    }

    /** Distance from the cursor center that the glow can reach, including the pulse scale. */
    private float getSmoothCursorGlowExtent() {
        float halfSize = Math.max(mSmoothCursorBounds.width(), mSmoothCursorBounds.height()) * 0.5f;
        return (halfSize + Math.max(0.f, mSmoothCursorGlowRadius)) * 1.15f;
    }

    private void ensureSmoothCursorGlowGradient(int cursorRgb) {
        if (mSmoothCursorGlowGradient != null
            && mSmoothCursorGlowGradientRadius == mSmoothCursorGlowRadius
            && mSmoothCursorGlowGradientColor == cursorRgb) {
            return;
        }

        int opaque = 0xff000000 | cursorRgb;
        // Fade most of the alpha before the outer edge so the halo stays close to the cursor
        // instead of washing the surrounding cells.
        int middle = (0x59 << 24) | cursorRgb;
        mSmoothCursorGlowGradient = new RadialGradient(0.f, 0.f, mSmoothCursorGlowRadius,
            new int[]{opaque, middle, cursorRgb}, new float[]{0.f, 0.5f, 1.f}, Shader.TileMode.CLAMP);
        mSmoothCursorGlowGradientRadius = mSmoothCursorGlowRadius;
        mSmoothCursorGlowGradientColor = cursorRgb;
        mSmoothCursorGlowPaint.setShader(mSmoothCursorGlowGradient);
    }

    private void drawSmoothCursorText(Canvas canvas) {
        final float spacing = mRenderer.mFontLineSpacing;
        final float offset = mRenderer.mFontLineSpacingAndAscent;
        final float fontWidth = mRenderer.mFontWidth;
        final int columns = mEmulator.mColumns;
        final int rows = mEmulator.mRows;

        int firstRow = (int) Math.floor((mSmoothCursorBounds.top - offset) / spacing + mTopRow);
        int lastRow = (int) Math.floor((mSmoothCursorBounds.bottom - offset) / spacing + mTopRow);
        int firstColumn = (int) Math.floor(mSmoothCursorBounds.left / fontWidth);
        int lastColumn = (int) Math.ceil(mSmoothCursorBounds.right / fontWidth) - 1;

        firstRow = Math.max(0, firstRow);
        lastRow = Math.min(rows - 1, lastRow);
        firstColumn = Math.max(0, firstColumn);
        lastColumn = Math.min(columns - 1, lastColumn);
        if (firstRow > lastRow || firstColumn > lastColumn) return;

        int[] palette = mEmulator.mColors.mCurrentColors;

        canvas.save();
        canvas.clipPath(mSmoothCursorPath);
        int background = palette[TextStyle.COLOR_INDEX_BACKGROUND];
        for (int row = firstRow; row <= lastRow; row++) {
            for (int column = firstColumn; column <= lastColumn; ) {
                int consumed = mRenderer.drawCellText(canvas, mEmulator, mTopRow, row, column, background);
                column += Math.max(1, consumed);
            }
        }
        canvas.restore();
    }

    private int getCursorCellColumns(int row, int column) {
        TerminalBuffer screen = mEmulator.getScreen();
        TerminalRow lineObject = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row));
        char[] line = lineObject.mText;
        int charsUsed = lineObject.getSpaceUsed();
        int charIndex = 0;
        int currentColumn = 0;
        while (currentColumn <= column && charIndex < charsUsed) {
            char charAtIndex = line[charIndex];
            boolean highSurrogate = Character.isHighSurrogate(charAtIndex);
            int codePoint = highSurrogate && charIndex + 1 < charsUsed
                ? Character.toCodePoint(charAtIndex, line[charIndex + 1]) : charAtIndex;
            int width = WcWidth.width(codePoint);
            if (width <= 0) width = 1;
            if (currentColumn == column) return width;
            currentColumn += width;
            charIndex += highSurrogate ? 2 : 1;
        }
        return 1;
    }

    /**
     * Set terminal cursor blinker rate. It must be between {@link #TERMINAL_CURSOR_BLINK_RATE_MIN}
     * and {@link #TERMINAL_CURSOR_BLINK_RATE_MAX}, otherwise it will be disabled.
     *
     * The {@link #setTerminalCursorBlinkerState(boolean, boolean)} must be called after this
     * for changes to take effect if not disabling.
     *
     * @param blinkRate The value to set.
     * @return Returns {@code true} if setting blinker rate was successfully set, otherwise [@code false}.
     */
    public synchronized boolean setTerminalCursorBlinkerRate(int blinkRate) {
        boolean result;

        // If cursor blinking rate is not valid
        if (blinkRate != 0 && (blinkRate < TERMINAL_CURSOR_BLINK_RATE_MIN || blinkRate > TERMINAL_CURSOR_BLINK_RATE_MAX)) {
            mClient.logError(LOG_TAG, "The cursor blink rate must be in between " + TERMINAL_CURSOR_BLINK_RATE_MIN + "-" + TERMINAL_CURSOR_BLINK_RATE_MAX + ": " + blinkRate);
            mTerminalCursorBlinkerRate = 0;
            result = false;
        } else {
            mClient.logVerbose(LOG_TAG, "Setting cursor blinker rate to " + blinkRate);
            mTerminalCursorBlinkerRate = blinkRate;
            result = true;
        }

        if (mTerminalCursorBlinkerRate == 0) {
            mClient.logVerbose(LOG_TAG, "Cursor blinker disabled");
            stopTerminalCursorBlinker();
        }

        return result;
    }

    /**
     * Sets whether cursor blinker should be started or stopped. Cursor blinker will only be
     * started if {@link #mTerminalCursorBlinkerRate} does not equal 0 and is between
     * {@link #TERMINAL_CURSOR_BLINK_RATE_MIN} and {@link #TERMINAL_CURSOR_BLINK_RATE_MAX}.
     *
     * This should be called when the view holding this activity is resumed or stopped so that
     * cursor blinker does not run when activity is not visible. If you call this on onResume()
     * to start cursor blinking, then ensure that {@link #mEmulator} is set, otherwise wait for the
     * {@link TerminalViewClient#onEmulatorSet()} event after calling {@link #attachSession(TerminalSession)}
     * for the first session added in the activity since blinking will not start if {@link #mEmulator}
     * is not set, like if activity is started again after exiting it with double back press. Do not
     * call this directly after {@link #attachSession(TerminalSession)} since {@link #updateSize()}
     * may return without setting {@link #mEmulator} since width/height may be 0. Its called again in
     * {@link #onSizeChanged(int, int, int, int)}. Calling on onResume() if emulator is already set
     * is necessary, since onEmulatorSet() may not be called after activity is started after device
     * display timeout with double tap and not power button.
     *
     * It should also be called on the
     * {@link com.termux.terminal.TerminalSessionClient#onTerminalCursorStateChange(boolean)}
     * callback when cursor is enabled or disabled so that blinker is disabled if cursor is not
     * to be shown. It should also be checked if activity is visible if blinker is to be started
     * before calling this.
     *
     * It should also be called after terminal is reset with {@link TerminalSession#reset()} in case
     * cursor blinker was disabled before reset due to call to
     * {@link com.termux.terminal.TerminalSessionClient#onTerminalCursorStateChange(boolean)}.
     *
     * How cursor blinker starting works is by registering a {@link Runnable} with the looper of
     * the main thread of the app which when run, toggles the cursor blinking state and re-registers
     * itself to be called with the delay set by {@link #mTerminalCursorBlinkerRate}. When cursor
     * blinking needs to be disabled, we just cancel any callbacks registered. We don't run our own
     * "thread" and let the thread for the main looper do the work for us, whose usage is also
     * required to update the UI, since it also handles other calls to update the UI as well based
     * on a queue.
     *
     * Note that when moving cursor in text editors like nano, the cursor state is quickly
     * toggled `-> off -> on`, which would call this very quickly sequentially. So that if cursor
     * is moved 2 or more times quickly, like long hold on arrow keys, it would trigger
     * `-> off -> on -> off -> on -> ...`, and the "on" callback at index 2 is automatically
     * cancelled by next "off" callback at index 3 before getting a chance to be run. For this case
     * we log only if {@link #TERMINAL_VIEW_KEY_LOGGING_ENABLED} is enabled, otherwise would clutter
     * the log. We don't start the blinking with a delay to immediately show cursor in case it was
     * previously not visible.
     *
     * @param start If cursor blinker should be started or stopped.
     * @param startOnlyIfCursorEnabled If set to {@code true}, then it will also be checked if the
     *                                 cursor is even enabled by {@link TerminalEmulator} before
     *                                 starting the cursor blinker.
     */
    public synchronized void setTerminalCursorBlinkerState(boolean start, boolean startOnlyIfCursorEnabled) {
        // Stop any existing cursor blinker callbacks
        stopTerminalCursorBlinker();

        if (mEmulator == null) return;

        if (mSmoothCursorEnabled) {
            mEmulator.setCursorBlinkingEnabled(false);
            if (start) scheduleSmoothCursorFrame();
            else stopSmoothCursorFrame();
            return;
        }

        mEmulator.setCursorBlinkingEnabled(false);

        if (start) {
            // If cursor blinker is not enabled or is not valid
            if (mTerminalCursorBlinkerRate < TERMINAL_CURSOR_BLINK_RATE_MIN || mTerminalCursorBlinkerRate > TERMINAL_CURSOR_BLINK_RATE_MAX)
                return;
            // If cursor blinder is to be started only if cursor is enabled
            else if (startOnlyIfCursorEnabled && ! mEmulator.isCursorEnabled()) {
                if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
                    mClient.logVerbose(LOG_TAG, "Ignoring call to start cursor blinker since cursor is not enabled");
                return;
            }

            // Start cursor blinker runnable
            if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
                mClient.logVerbose(LOG_TAG, "Starting cursor blinker with the blink rate " + mTerminalCursorBlinkerRate);
            if (mTerminalCursorBlinkerHandler == null)
                mTerminalCursorBlinkerHandler = new Handler(Looper.getMainLooper());
            mTerminalCursorBlinkerRunnable = new TerminalCursorBlinkerRunnable(mEmulator, mTerminalCursorBlinkerRate);
            mEmulator.setCursorBlinkingEnabled(true);
            mTerminalCursorBlinkerRunnable.run();
        }
    }

    /**
     * Cancel the terminal cursor blinker callbacks
     */
    private void stopTerminalCursorBlinker() {
        if (mTerminalCursorBlinkerHandler != null && mTerminalCursorBlinkerRunnable != null) {
            if (TERMINAL_VIEW_KEY_LOGGING_ENABLED)
                mClient.logVerbose(LOG_TAG, "Stopping cursor blinker");
            mTerminalCursorBlinkerHandler.removeCallbacks(mTerminalCursorBlinkerRunnable);
        }
    }

    private class TerminalCursorBlinkerRunnable implements Runnable {

        private TerminalEmulator mEmulator;
        private final int mBlinkRate;

        // Initialize with false so that initial blink state is visible after toggling
        boolean mCursorVisible = false;

        public TerminalCursorBlinkerRunnable(TerminalEmulator emulator, int blinkRate) {
            mEmulator = emulator;
            mBlinkRate = blinkRate;
        }

        public void setEmulator(TerminalEmulator emulator) {
            mEmulator = emulator;
        }

        public void run() {
            try {
                if (mEmulator != null) {
                    // Toggle the blink state and then invalidate() the view so
                    // that onDraw() is called, which then calls TerminalRenderer.render()
                    // which checks with TerminalEmulator.shouldCursorBeVisible() to decide whether
                    // to draw the cursor or not
                    mCursorVisible = !mCursorVisible;
                    //mClient.logVerbose(LOG_TAG, "Toggling cursor blink state to " + mCursorVisible);
                    mEmulator.setCursorBlinkState(mCursorVisible);
                    invalidate();
                }
            } finally {
                // Recall the Runnable after mBlinkRate milliseconds to toggle the blink state
                mTerminalCursorBlinkerHandler.postDelayed(this, mBlinkRate);
            }
        }
    }



    /**
     * Define functions required for text selection and its handles.
     */
    TextSelectionCursorController getTextSelectionCursorController() {
        if (mTextSelectionCursorController == null) {
            mTextSelectionCursorController = new TextSelectionCursorController(this);

            final ViewTreeObserver observer = getViewTreeObserver();
            if (observer != null) {
                observer.addOnTouchModeChangeListener(mTextSelectionCursorController);
            }
        }

        return mTextSelectionCursorController;
    }

    private void showTextSelectionCursors(MotionEvent event) {
        getTextSelectionCursorController().show(event);
    }

    private boolean hideTextSelectionCursors() {
        return getTextSelectionCursorController().hide();
    }

    private void renderTextSelection() {
        if (mTextSelectionCursorController != null)
            mTextSelectionCursorController.render();
    }

    public boolean isSelectingText() {
        if (mTextSelectionCursorController != null) {
            return mTextSelectionCursorController.isActive();
        } else {
            return false;
        }
    }

    /** Get the currently selected text if selecting. */
    public String getSelectedText() {
        if (isSelectingText() && mTextSelectionCursorController != null)
            return mTextSelectionCursorController.getSelectedText();
        else
            return null;
    }

    /** Get the selected text stored before "MORE" button was pressed on the context menu. */
    @Nullable
    public String getStoredSelectedText() {
        return mTextSelectionCursorController != null ? mTextSelectionCursorController.getStoredSelectedText() : null;
    }

    /** Unset the selected text stored before "MORE" button was pressed on the context menu. */
    public void unsetStoredSelectedText() {
        if (mTextSelectionCursorController != null) mTextSelectionCursorController.unsetStoredSelectedText();
    }

    private ActionMode getTextSelectionActionMode() {
        if (mTextSelectionCursorController != null) {
            return mTextSelectionCursorController.getActionMode();
        } else {
            return null;
        }
    }

    public void startTextSelectionMode(MotionEvent event) {
        if (!requestFocus()) {
            return;
        }

        showTextSelectionCursors(event);
        mClient.copyModeChanged(isSelectingText());

        invalidate();
    }

    public void stopTextSelectionMode() {
        if (hideTextSelectionCursors()) {
            mClient.copyModeChanged(isSelectingText());
            invalidate();
        }
    }

    private void decrementYTextSelectionCursors(int decrement) {
        if (mTextSelectionCursorController != null) {
            mTextSelectionCursorController.decrementYTextSelectionCursors(decrement);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();

        if (mTextSelectionCursorController != null) {
            getViewTreeObserver().addOnTouchModeChangeListener(mTextSelectionCursorController);
        }

        if (mSmoothCursorEnabled) scheduleSmoothCursorFrame();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();

        stopSmoothCursorFrame();
        resetSynchronizedOutput();

        if (mTextSelectionCursorController != null) {
            // Might solve the following exception
            // android.view.WindowLeaked: Activity com.termux.app.TermuxActivity has leaked window android.widget.PopupWindow
            stopTextSelectionMode();

            getViewTreeObserver().removeOnTouchModeChangeListener(mTextSelectionCursorController);
            mTextSelectionCursorController.onDetached();
        }
    }



    /**
     * Define functions required for long hold toolbar.
     */
    private final Runnable mShowFloatingToolbar = new Runnable() {
        @RequiresApi(api = Build.VERSION_CODES.M)
        @Override
        public void run() {
            if (getTextSelectionActionMode() != null) {
                getTextSelectionActionMode().hide(0);  // hide off.
            }
        }
    };

    @RequiresApi(api = Build.VERSION_CODES.M)
    private void showFloatingToolbar() {
        if (getTextSelectionActionMode() != null) {
            int delay = ViewConfiguration.getDoubleTapTimeout();
            postDelayed(mShowFloatingToolbar, delay);
        }
    }

    @RequiresApi(api = Build.VERSION_CODES.M)
    void hideFloatingToolbar() {
        if (getTextSelectionActionMode() != null) {
            removeCallbacks(mShowFloatingToolbar);
            getTextSelectionActionMode().hide(-1);
        }
    }

    public void updateFloatingToolbarVisibility(MotionEvent event) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && getTextSelectionActionMode() != null) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    hideFloatingToolbar();
                    break;
                case MotionEvent.ACTION_UP:  // fall through
                case MotionEvent.ACTION_CANCEL:
                    showFloatingToolbar();
            }
        }
    }

}
