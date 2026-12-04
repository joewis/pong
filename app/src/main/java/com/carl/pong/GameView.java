package com.carl.pong;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.util.Locale;

/**
 * Pong, drawn and simulated in one custom View.
 *
 * Design notes:
 *  - Paddles are positioned directly from the finger, not steered towards it. The
 *    finger is the paddle; any lag would make the game feel broken on a phone.
 *  - Each finger owns one half of the screen. A pointer keeps its half even if it
 *    wanders across the centre line, so a sloppy drag never hands your paddle to
 *    the other player.
 *  - The ball is tested against the paddle plane between frames, so a fast ball
 *    cannot tunnel through a paddle.
 *  - Sizes derive from the view height and the display cutout, so the court reads
 *    the same on a small phone, a tablet, or a phone held the other way round.
 */
public class GameView extends View implements Choreographer.FrameCallback {

    private static final int MENU = 0;
    private static final int SERVE = 1;
    private static final int PLAY = 2;
    private static final int OVER = 3;
    private static final int PAUSED = 4;

    private static final int WIN_SCORE = 7;

    /**
     * Spin ceiling in radians per second. A two-second crossing at 1.0 rad/s bends the
     * ball by ~115°, so a hard swipe hooks visibly; the reference speed below decides
     * how hard a swipe has to be to reach it.
     */
    private static final float SPIN_MAX = 1.8f;
    private static final float SPIN_REF = 0.6f;    // x view height, paddle px/s for full spin
    private static final float SPIN_DECAY = 0.10f; // per second; spin outlives a crossing
    private static final float CURVE_GUARD = 2.0f; // stop curling past ~63° from the horizontal

    /* Computer difficulty. Named levels rather than a percentage: a single "skill" knob
       would just be a speed dial, and speed is the one thing that never limited this
       opponent — it always had 2.2x the pace it needed. What changes across the ladder
       is how much it knows and how late it acts. */
    private static final int EASY = 0;
    private static final int NORMAL = 1;
    private static final int HARD = 2;
    private static final int IMPOSSIBLE = 3;

    // NORMAL is the beginner level: same hands as EASY, but it learns the spin once the
    // ball is past the net. HARD is what used to be NORMAL — it beat most players, which
    // is the wrong place to put the middle of a four-step ladder.
    private static final long[] REACTION_MS = {250, 250, 140, 0};
    // NORMAL aims more precisely than EASY while keeping EASY's reaction time and speed;
    // its only other edge is reading spin once the ball is past the net.
    private static final float[] AIM_SIGMA = {0.100f, 0.050f, 0.050f, 0f};    // x view height
    /* Paddle speed is a fixed number per level, not a fraction of whatever the ball is
       doing. A paddle that speeds up with the rally is a paddle that can never be beaten
       by a fast ball: the two rise together and the gap between them never opens. Fixed,
       the ball's acceleration is the thing that finally beats the hand. */
    /* Fixed per level, in multiples of the top ball speed: 0.21 keeps EASY and NORMAL at
       the speed they used to have at the start of a rally and never lets them gain any;
       IMPOSSIBLE is the measured value that puts a rally between 15 and 20 seconds. */
    private static float[] SPEED_FACTOR = {0.21f, 0.21f, 0.28f, 0.72f}; // x top ball speed
    /* The two things a paddle actually controls at contact: how far off centre it takes
       the ball, and which way it is swinging (the only input to the spin). Every
       combination is a candidate shot, flown forward with the ball's own physics and
       judged by how far the opponent has to run. */
    private static final float[] SHOT_OFFSETS = {-0.90f, -0.65f, -0.40f, -0.20f, 0f,
                                                 0.20f, 0.40f, 0.65f, 0.90f};
    private static final float[] SHOT_BENDS = {0f, -1f, 1f};   // x achievable bend
    private static final String[] LEVEL_NAMES = {"EASY", "NORMAL", "HARD", "IMPOSSIBLE"};

    private static final int INK = 0xFF0B0F14;
    private static final int AMBER = 0xFFFFC15E;
    private static final int MINT = 0xFF5FE0B0;
    private static final int PAPER = 0xFFF4F7FA;
    private static final int MUTED = 0xFF9FB0C2;
    /** A spent life: present, but unmistakably out of play against the dark court. */
    private static final int LOST_PIP = 0xFF39424E;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private final float density;
    private final Choreographer choreographer = Choreographer.getInstance();

    private int state = MENU;
    private int pausedFrom = -1;
    /** One mode field, three cases: what differs is only which side a human holds. */
    private static final int MODE_VS_CPU = 0;   // human right, computer left
    private static final int MODE_TWO    = 1;   // a human at each end
    private static final int MODE_DEMO   = 2;   // computer at both ends, no input
    private static final String[] MODE_NAMES = {"vs_cpu", "two", "cpu_vs_cpu"};
    private int mode = MODE_VS_CPU;

    private float w, h;
    private float paddleW, paddleH, ballR;
    private float leftPaddleX, rightPaddleX;
    private float wallTop, wallBottom;
    private float livesLeftX, livesRightX, livesW, livesTop, livesBottom;
    /** The side that sets type size: the height in landscape, the width in portrait. */
    private float typeU = 1f;
    private boolean portraitScreen;
    /** Screen size; the court keeps its own landscape-shaped coordinates (w x h). */
    private float screenW = 1f, screenH = 1f;
    /** Menu and overlays are laid out in screen coordinates; the court is not. */
    private float menuW = 1f, menuH = 1f;
    private float leftY, rightY;

    private int insetLeft, insetTop, insetRight, insetBottom;

    private float baseSpeed, maxSpeed;
    private float serveTimer;
    private int countdownShown;          // the beat already sounded
    private long rallyStartMs;
    private int rallyHits;
    private boolean splitThisRally;
    private int serveDir = 1;

    private boolean curveEnabled;
    private float leftPrevY, rightPrevY, leftVy, rightVy;
    private long lastSpinLog;

    /**
     * The last few frames of paddle speed. A player stops their finger the moment the
     * ball arrives far more often than they swipe *through* it, and an instantaneous
     * reading then reports zero and kills the spin. Contact uses the strongest recent
     * swing instead, which is what a hand actually does.
     */
    private static final int SWING_MEMORY = 8;
    private final float[] leftSwing = new float[SWING_MEMORY];
    private final float[] rightSwing = new float[SWING_MEMORY];
    private int swingHead;

    private final SharedPreferences prefs;
    private final java.util.Random rng = new java.util.Random();

    private int difficulty = NORMAL;
    private boolean autoPlay;      // debug harness: a stand-in opponent, see startMatch
    private long lastAiThink;
    private float aiTargetY;
    private float aiTargetYRight;
    private final float[] plannedOffset = new float[2];
    private final float[] plannedBend = new float[2];
    private final float[] plannedContact = new float[2];
    private long lastPlanLog;

    /* Items. One is on the field at a time. The ball picks an effect up by passing over
       it, and the effect lands on whoever touches the ball next — which is the other
       player, so an item is a weapon rather than a gift. */
    private static final int ITEM_FROZEN = 0, ITEM_POISON = 1, ITEM_TURBO = 2, ITEM_SPLIT = 3;
    private static final String[] ITEM_NAMES = {"frozen", "poison", "turbo", "split"};
    private static final int[] ITEM_COLOURS = {0xFF7FD4FF, 0xFFC08CFF, 0xFFFF9A5E, 0xFF8FE3FF};
    private static long FROZEN_MS = 2200L;
    private static long POISON_MS = 4000L;
    /* Freeze is deliberately short and not too deep: it can land on top of a split or a
       turbo, and a long helpless window on a two-ball rally is a lost point, not a
       handicap. 1.5 s at 30% still costs the wide shot and still reads on screen. */
    private static float FROZEN_PACE = 0.22f;      // x paddle speed while frozen
    private static float POISON_WOBBLE = 0.050f;   // x court height, human hands
    private static float POISON_SIGMA = 3.5f;      // x the level's own aim error
    /* Poison has to add an error of its own: at IMPOSSIBLE the level's aim error is zero,
       so a multiplier of it is a multiplier of nothing and the item did nothing at all. */
    private static float POISON_ERROR = 0.22f;    // x court height, flat
    private static final float COUNTDOWN_S = 3f;         // beats before a serve
    private static final float ITEM_RADIUS = 0.055f;     // x court height
    /* Items are events, not furniture. When one leaves the court the court stays empty
       for a while, so an item is worth crossing for when it appears. */
    private static long ITEM_QUIET_MIN_MS = 1500L;
    private static long ITEM_QUIET_MAX_MS = 4000L;
    private static long ITEM_LIFETIME_MS = 6000L;

    private int itemType = -1;
    private float itemX, itemY, itemR;
    private long itemRespawnAt;
    private long itemExpiresAt;
    /* Turbo is a multiplier on the rally pace that fades, and it stacks: three items in a
       row put the ball at 1.35^3 of the pace, but each fades over a couple of seconds. */
    private static float TURBO_FACTOR = 1.50f;      // one item
    private static float TURBO_MAX = 2.2f;         // a ceiling nobody reaches by accident
    private static float TURBO_DECAY_S = 2.5f;      // time constant of the fade
    private static final float CONTACT_JITTER = (float) Math.toRadians(1.2);

    /* How fast a rally gets quicker, and how far past the nominal maximum it may run. The
       cap is the reason a rally can outlive the player's patience: the ball stops
       accelerating while the paddle does not. */
    private static float PACE_CLIMB = 1.090f;
    private static float PACE_CAP = 1.05f;          // x maxSpeed
    /* Item type is drawn by weight: the split ends rallies by itself, so making it rarer
       is the cheapest way to get variety in how a point arrives. */
    private static int[] ITEM_WEIGHTS = {3, 3, 3, 2};   // frozen, poison, turbo, split
    /* Debug builds only: play match after match without a finger, so the two hands can be
       compared over hundreds of points. A release build never sets this. */
    private static boolean AUTOPLAY = false;
    private long restartAt;
    /* A rally that has gone on too long has to end. Items end some, but the paddle moves
       at a fixed fraction of the pace, so a fast ball alone can never beat it: the hands
       speed up with the ball. After this many seconds the ball starts to heat up on top
       of the pace, which does shrink the ground the hand can cover. */
    private static float RALLY_HEAT_S = 12f;       // 0 = off
    private static float RALLY_HEAT_RATE = 0.08f;  // x pace, added per second past the clock
    private static float RALLY_HEAT_MAX = 2.0f;
    /* The pace the rally has reached, without items. Paddle speed is a fraction of THIS,
       never of the ball's actual speed: a paddle that scales with the ball keeps its
       ratio through a turbo, which is exactly what made turbo do nothing. */
    private float rallySpeed;
    private final long[] frozenUntil = new long[2];      // 0 = left, 1 = right
    private final long[] poisonedUntil = new long[2];
    private float humanTargetLeft, humanTargetRight;
    private long lastAiThinkRight;

    private int scoreLeft, scoreRight;

    private int leftPointer = -1;
    private int rightPointer = -1;

    private boolean running;
    private long lastFrameNanos;
    private long lastCaptureCheck;
    private long demoHintUntil;

    /**
     * One ball. A rally has one; the split item makes two, and the second is a ball in
     * every respect — its own speed, spin, trail and carried effects — because the point
     * of the item is that no paddle can cover both.
     */
    private static final class Ball {
        float x, y, vx, vy;
        float prevX, prevY;
        float spin;                  // rad/s, applied to the ball's direction
        float spinPhase;             // for the little rotation marker
        float speed;
        float heat = 1f;             // the ball warms up as a rally runs long
        float delay;                 // seconds before this ball starts moving
        float turbo = 1f;
        boolean carriesFreeze, carriesPoison;
        final float[] trailX = new float[45];
        final float[] trailY = new float[45];
        int trailCount, trailHead;

        void copyFrom(Ball other) {
            x = other.x;
            y = other.y;
            vx = other.vx;
            vy = other.vy;
            prevX = other.prevX;
            prevY = other.prevY;
            spin = other.spin;
            spinPhase = other.spinPhase;
            speed = other.speed;
            turbo = other.turbo;
            heat = other.heat;
            delay = 0f;
            carriesFreeze = other.carriesFreeze;
            carriesPoison = other.carriesPoison;
            trailCount = 0;
            trailHead = 0;
        }
    }

    private static final int MAX_BALLS = 2;
    /* The two balls must not arrive together: a simultaneous double arrival is a coin
       toss, not a test of hands. The twin peels off this much later. */
    private static float SPLIT_DELAY_S = 0.30f;
    /* And it travels slower than the ball it came off, so the gap between the two
       arrivals grows instead of staying fixed: the further the rally has to travel, the
       more time the second hand gets to come back across the court. */
    private static float SPLIT_TWIN_PACE = 0.85f;
    private final Ball[] balls = {new Ball(), new Ball()};
    private int ballCount = 1;

    private final RectF cpuButton = new RectF();
    private final RectF twoButton = new RectF();
    private final RectF demoButton = new RectF();
    private final RectF curveButton = new RectF();
    private final RectF[] diffPills = {new RectF(), new RectF(), new RectF(), new RectF()};

    private final SoundBank sounds;

    public GameView(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        setBackgroundColor(INK);
        setFocusable(true);
        text.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        sounds = new SoundBank(context);
        prefs = context.getSharedPreferences("pong", Context.MODE_PRIVATE);
        curveEnabled = prefs.getBoolean("curve", false);
        difficulty = Math.max(EASY, Math.min(IMPOSSIBLE, prefs.getInt("difficulty", NORMAL)));
        loadTuning(context);
    }

    /* --------------------------------------------------------- experiment rig */

    /**
     * Debug builds read tune.properties from the app's external files directory and apply
     * it over the compiled defaults, so two configurations can be compared by writing a
     * file and restarting instead of rebuilding. A release build never looks for it: the
     * numbers that ship are the numbers in the source.
     */
    private void loadTuning(Context context) {
        if (!BuildConfig.DEBUG) return;
        File file = new File(context.getExternalFilesDir(null), "tune.properties");
        if (!file.exists()) return;
        StringBuilder applied = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String key = line.substring(0, eq).trim();
                String value = line.substring(eq + 1).trim();
                if (applyTuning(key, value)) applied.append(key).append(' ').append(value).append("; ");
            }
        } catch (IOException e) {
            log("PONG_TUNE error=" + e.getClass().getSimpleName());
            return;
        }
        log("PONG_TUNE " + applied);
    }

    private boolean applyTuning(String key, String value) {
        try {
            switch (key) {
                case "pace_climb": PACE_CLIMB = Float.parseFloat(value); break;
                case "pace_cap": PACE_CAP = Float.parseFloat(value); break;
                case "speed_imp": SPEED_FACTOR[IMPOSSIBLE] = Float.parseFloat(value); break;
                case "speed_hard": SPEED_FACTOR[HARD] = Float.parseFloat(value); break;
                case "speed_norm": SPEED_FACTOR[NORMAL] = Float.parseFloat(value); break;
                case "frozen_ms": FROZEN_MS = Long.parseLong(value); break;
                case "frozen_pace": FROZEN_PACE = Float.parseFloat(value); break;
                case "poison_ms": POISON_MS = Long.parseLong(value); break;
                case "poison_sigma": POISON_SIGMA = Float.parseFloat(value); break;
                case "poison_error": POISON_ERROR = Float.parseFloat(value); break;
                case "quiet_min": ITEM_QUIET_MIN_MS = Long.parseLong(value); break;
                case "quiet_max": ITEM_QUIET_MAX_MS = Long.parseLong(value); break;
                case "item_life": ITEM_LIFETIME_MS = Long.parseLong(value); break;
                case "turbo_factor": TURBO_FACTOR = Float.parseFloat(value); break;
                case "turbo_max": TURBO_MAX = Float.parseFloat(value); break;
                case "turbo_decay": TURBO_DECAY_S = Float.parseFloat(value); break;
                case "split_delay": SPLIT_DELAY_S = Float.parseFloat(value); break;
                case "split_pace": SPLIT_TWIN_PACE = Float.parseFloat(value); break;
                case "autoplay": AUTOPLAY = "1".equals(value); break;
                case "heat_s": RALLY_HEAT_S = Float.parseFloat(value); break;
                case "heat_rate": RALLY_HEAT_RATE = Float.parseFloat(value); break;
                case "heat_max": RALLY_HEAT_MAX = Float.parseFloat(value); break;
                case "weights": {
                    String[] parts = value.split("[, ]+");
                    if (parts.length != 4) return false;
                    int[] w = new int[4];
                    for (int i = 0; i < 4; i++) w[i] = Integer.parseInt(parts[i]);
                    ITEM_WEIGHTS = w;
                    break;
                }
                default: return false;
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /* ------------------------------------------------------------------ layout */

    @Override
    protected void onSizeChanged(int width, int height, int oldw, int oldh) {
        super.onSizeChanged(width, height, oldw, oldh);
        screenW = width;
        screenH = height;
        portraitScreen = height > width;

        // The court is designed portrait-agnostic but landscape-shaped: a wide field
        // with a paddle at each end and the ball crossing between them. In portrait it
        // is drawn turned 90 degrees, so the field the players see is the same one as
        // before — it simply runs up the phone instead of across it.
        w = portraitScreen ? height : width;
        h = portraitScreen ? width : height;

        layoutMetrics();
        if (state == MENU) resetBallToCentre();
    }

    /**
     * Insets arrive after the first size, and in landscape the cutout sits on a side,
     * so both call into here rather than duplicating the maths.
     */
    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            android.graphics.Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            applyInsets(bars.left, bars.top, bars.right, bars.bottom);
        } else {
            applyInsets(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
        }
        layoutMetrics();
        invalidate();
        return super.onApplyWindowInsets(insets);
    }

    /**
     * Insets arrive in screen coordinates, but the court works in its own turned frame
     * in portrait: the screen's top edge is the court's left end, and so on round.
     */
    private void applyInsets(int left, int top, int right, int bottom) {
        portraitScreen = screenH > screenW;
        if (portraitScreen) {
            insetLeft = top;
            insetRight = bottom;
            insetTop = right;
            insetBottom = left;
        } else {
            insetLeft = left;
            insetTop = top;
            insetRight = right;
            insetBottom = bottom;
        }
    }

    private void layoutMetrics() {
        if (w <= 0 || h <= 0) return;

        // Everything textual scales off the short side, so the same numbers work in
        // both orientations: the height in landscape, the width in portrait.
        portraitScreen = screenH > screenW;
        typeU = Math.min(w, h);

        paddleW = Math.max(typeU * 0.032f, 10f);
        paddleH = h * 0.235f;
        ballR = Math.max(typeU * 0.027f, 7f);

        // A thumb resting on the glass hides roughly a centimetre of screen, which is
        // exactly where the paddle sits. Inset both paddles by that much so the finger
        // stays outside the court and the bar stays visible. Reach costs nothing: the
        // whole half of the screen steers a paddle, not the bar itself.
        float thumbRoom = density * 160f / 2.54f;
        float sideGap = Math.max(insetLeft, h * 0.045f) + thumbRoom;
        float sideGapRight = Math.max(insetRight, h * 0.045f) + thumbRoom;
        leftPaddleX = sideGap;
        rightPaddleX = w - sideGapRight - paddleW;

        wallTop = insetTop + h * 0.020f;
        wallBottom = h - insetBottom - h * 0.020f;

        // Lives live in the same 1cm band the thumb rests on: seven capsules in
        // the outermost centimetre of each edge, so the count costs no court
        // space and never sits under the ball.
        float stripPad = thumbRoom * 0.18f;
        livesW = thumbRoom * 0.64f;
        livesLeftX = insetLeft + stripPad;
        livesRightX = w - insetRight - stripPad - livesW;
        livesTop = wallTop;
        livesBottom = wallBottom;

        // Speed scales with the court so a rally lasts the same time on any screen.
        baseSpeed = w * 0.44f;
        maxSpeed = w * 1.00f;

        // Menu geometry lives in screen coordinates, unlike the court: portrait has no
        // spare width, so the start buttons take nearly half the screen each there,
        // while landscape keeps its wide pairing.
        menuW = screenW;
        menuH = screenH;
        float bh = Math.min(menuH * 0.170f, typeU * 0.24f);
        float gap = menuW * 0.030f;
        float cy = menuH * 0.560f;
        // Three modes share one row now, so each card is sized from the space three
        // need. Two cards used 43% of the width in portrait; three get 30%.
        float bw = Math.min((menuW * 0.94f - gap * 2f) / 3f, menuH * 0.46f);
        float rowLeft = menuW / 2f - (bw * 1.5f + gap);
        cpuButton.set(rowLeft, cy - bh / 2f, rowLeft + bw, cy + bh / 2f);
        twoButton.set(rowLeft + bw + gap, cy - bh / 2f, rowLeft + bw * 2f + gap, cy + bh / 2f);
        demoButton.set(rowLeft + (bw + gap) * 2f, cy - bh / 2f,
                rowLeft + bw * 3f + gap * 2f, cy + bh / 2f);

        float total = Math.min(menuW * 0.80f, menuH * 1.16f);
        float pillGap = total * 0.018f;
        float pillW = (total - pillGap * 3) / 4f;
        float pillTop = menuH * 0.706f;
        float pillH = Math.min(menuH * 0.080f, typeU * 0.110f);
        float left = menuW / 2f - total / 2f;
        for (int i = 0; i < diffPills.length; i++) {
            float x = left + i * (pillW + pillGap);
            diffPills[i].set(x, pillTop, x + pillW, pillTop + pillH);
        }

        float cw = Math.min(menuW * 0.62f, typeU * 0.60f);
        float ch = Math.min(menuH * 0.095f, typeU * 0.130f);
        float cyy = menuH * 0.812f;
        curveButton.set(menuW / 2f - cw / 2f, cyy, menuW / 2f + cw / 2f, cyy + ch);

        clampPaddle(false);
        clampPaddle(true);
    }

    private void resetBallToCentre() {
        ballCount = 1;
        Ball ball = balls[0];
        ball.x = w / 2f;
        ball.y = h / 2f;
        ball.prevX = ball.x;
        ball.prevY = ball.y;
        ball.vx = 0f;
        ball.vy = 0f;
        ball.trailCount = 0;
        ball.spin = 0f;
        ball.speed = baseSpeed;
        ball.turbo = 1f;
        rallySpeed = baseSpeed;
        leftY = h / 2f;
        rightY = h / 2f;
        leftPrevY = leftY;
        rightPrevY = rightY;
        leftVy = 0f;
        rightVy = 0f;
    }

    /* ------------------------------------------------------------- match flow */

    private void startMatch(int newMode) {
        mode = newMode;
        humanTargetLeft = leftY;
        humanTargetRight = rightY;
        scoreLeft = 0;
        scoreRight = 0;
        resetBallToCentre();
        serve((Math.random() < 0.5) ? -1 : 1);
        autoPlay = BuildConfig.DEBUG && new File(
                getContext().getExternalFilesDir(null), "autoplay.req").exists();
        if (mode == MODE_DEMO && !curveEnabled) {
            // The demo is a showcase, and the showcase is the curve. Making it visible
            // keeps the menu's own pill honest rather than hiding a switch from the user.
            curveEnabled = true;
            prefs.edit().putBoolean("curve", true).apply();
            log("PONG_DEMO curve=on");
        }

        // The exit hint is a caption, not furniture: it is only useful in the first
        // seconds, and after that it would sit on top of the paddles for the whole match.
        demoHintUntil = mode == MODE_DEMO ? System.currentTimeMillis() + 4500L : 0L;
        log("PONG_MATCH mode=" + MODE_NAMES[mode]
                + (mode == MODE_TWO ? "" : " difficulty=" + LEVEL_NAMES[difficulty]));
    }

    private void serve(int dir) {
        serveDir = dir;
        aiTargetY = h / 2f;
        aiTargetYRight = h / 2f;
        lastAiThink = 0;
        lastAiThinkRight = 0;
        ballCount = 1;
        for (Ball b : balls) {
            b.x = w / 2f;
            b.y = h / 2f;
            b.prevX = b.x;
            b.prevY = b.y;
            b.vx = 0f;
            b.vy = 0f;
            b.speed = baseSpeed;
            b.turbo = 1f;
            b.trailCount = 0;
            b.spin = 0f;
            b.spinPhase = 0f;
        }
        rallySpeed = baseSpeed;
        
        frozenUntil[0] = frozenUntil[1] = 0L;
        poisonedUntil[0] = poisonedUntil[1] = 0L;
        itemType = -1;
        itemRespawnAt = System.currentTimeMillis() + quietPeriod();
        serveTimer = COUNTDOWN_S;
        countdownShown = 0;
        state = SERVE;
    }

    private void launchBall() {
        double spread = (Math.random() - 0.5) * 0.62;      // ±18° opening serve
        Ball ball = balls[0];
        rallyStartMs = System.currentTimeMillis();
        rallyHits = 0;
        splitThisRally = false;
        ball.vx = (float) (Math.cos(spread) * ball.speed * serveDir);
        ball.vy = (float) (Math.sin(spread) * ball.speed);
        state = PLAY;
        log("PONG_SERVE dir=" + serveDir);
    }

    private void afterPoint(int ballDirection) {
        if (scoreLeft >= WIN_SCORE || scoreRight >= WIN_SCORE) {
            state = OVER;
            log("PONG_OVER left=" + scoreLeft + " right=" + scoreRight);
            if (BuildConfig.DEBUG && AUTOPLAY && mode == MODE_DEMO) {
                restartAt = System.currentTimeMillis() + 1500L;
            }
            return;
        }
        serve(ballDirection);
        log("PONG_SCORE left=" + scoreLeft + " right=" + scoreRight);
    }

    /* ------------------------------------------------------------------ update */

    /** The finger is the paddle — unless a frozen paddle can only crawl after it. */
    private void applyHumanControl(float dt) {
        if (mode == MODE_TWO) {
            leftY = humanPaddleY(leftY, humanTargetLeft, dt, 0);
            rightY = humanPaddleY(rightY, humanTargetRight, dt, 1);
        } else if (mode == MODE_VS_CPU) {
            rightY = humanPaddleY(rightY, humanTargetRight, dt, 1);
        }
    }

    private float humanPaddleY(float y, float target, float dt, int side) {
        float next = target;
        if (effectActive(frozenUntil, side)) {
            float pace = h * FROZEN_PACE;
            float diff = target - y;
            float step = pace * dt;
            next = Math.abs(diff) <= step ? target : y + Math.signum(diff) * step;
        }
        if (effectActive(poisonedUntil, side)) {
            // Poisoned hands: a shake the player has to fight. That is what reduced
            // accuracy means when the aim is a finger rather than a number.
            next += (float) Math.sin(System.currentTimeMillis() / 38.0) * h * POISON_WOBBLE;
        }
        return next;
    }

    private static boolean effectActive(long[] until, int side) {
        return System.currentTimeMillis() < until[side];
    }

    private void update(float dt) {
        if (state == OVER && restartAt > 0 && System.currentTimeMillis() > restartAt) {
            restartAt = 0;
            log("PONG_MATCH left=" + scoreLeft + " right=" + scoreRight);
            scoreLeft = 0;
            scoreRight = 0;
            serve(rng.nextBoolean() ? 1 : -1);
        }
        applyHumanControl(dt);
        if (state == PLAY && itemType >= 0 && System.currentTimeMillis() > itemExpiresAt) {
            itemType = -1;                  // nobody played it: it leaves and the court rests
            itemRespawnAt = System.currentTimeMillis() + quietPeriod();
            log("PONG_ITEM_EXPIRE");
        } else if (itemType < 0 && state == PLAY && System.currentTimeMillis() > itemRespawnAt) {
            spawnItem();
        }
        if (state == SERVE) {
            int beat = (int) Math.ceil(serveTimer);
            if (beat >= 1 && beat <= 3 && beat != countdownShown) {
                countdownShown = beat;
                sounds.tick();
            }
            serveTimer -= dt;
            if (serveTimer <= 0) launchBall();
            return;
        }
        if (state != PLAY) return;

        trackPaddleVelocities(dt);
        if (autoPlay && mode != MODE_DEMO) driveStandInPlayer();
        stepBall(dt);
        // The computer defends the left end in every mode but two-player; the demo adds
        // a second mind at the right end, so both paddles play themselves.
        if (mode != MODE_TWO) stepComputer(dt, false);
        if (mode == MODE_DEMO) stepComputer(dt, true);
    }

    /**
     * Test harness, debug builds only: plays the left side so the computer can be put
     * under pressure without a human. It meets the ball off-centre on purpose, which is
     * what a competent player does to open up an angle.
     */
    private void driveStandInPlayer() {
        // The human holds the right paddle, so that is the side the stand-in plays in
        // one-player mode. In a two-player match it takes the left end instead, which
        // lets a test run reach the end screen that turns toward the top player.
        boolean driveRight = mode == MODE_VS_CPU;
        boolean incoming = driveRight ? balls[0].vx > 0 : balls[0].vx < 0;
        if (!incoming) {
            if (driveRight) humanTargetRight = clampY(rightY + (h / 2f - rightY) * 0.06f);
            else humanTargetLeft = clampY(leftY + (h / 2f - leftY) * 0.06f);
            return;
        }
        float face = driveRight ? rightPaddleX - ballR : leftPaddleX + paddleW + ballR;
        float time = (face - balls[0].x) / balls[0].vx;
        if (time <= 0) return;
        float intercept = foldIntoCourt(balls[0].y + balls[0].vy * time);
        float swing = (float) Math.sin(System.currentTimeMillis() / 900.0) * 0.7f;
        float target = clampY(intercept - swing * paddleH / 2f);
        // Drive the same target a finger would, so the freeze rules apply to the stand-in
        // player the way they apply to a human.
        if (driveRight) humanTargetRight = target;
        else humanTargetLeft = target;
    }

    /** Paddle speed per frame, smoothed: one finger jump must not read as a wild swing. */
    private void trackPaddleVelocities(float dt) {
        if (dt <= 0f) return;
        float lv = (leftY - leftPrevY) / dt;
        float rv = (rightY - rightPrevY) / dt;
        leftVy = leftVy * 0.55f + lv * 0.45f;
        rightVy = rightVy * 0.55f + rv * 0.45f;
        leftPrevY = leftY;
        rightPrevY = rightY;

        leftSwing[swingHead] = leftVy;
        rightSwing[swingHead] = rightVy;
        swingHead = (swingHead + 1) % SWING_MEMORY;
    }

    /** The strongest paddle speed of the last ~130 ms, keeping its sign. */
    private float recentSwing(boolean left) {
        float[] history = left ? leftSwing : rightSwing;
        float best = 0f;
        for (float v : history) {
            if (Math.abs(v) > Math.abs(best)) best = v;
        }
        return best;
    }

    /** One ball's frame. Returns true when it ended the point. */
    private boolean stepOneBall(Ball ball, float dt) {
        if (ball.turbo > 1f) {
            // A turbo is a shove, not a new top speed: it bleeds off with a time constant of
            // about a second and a half, and the ball's actual velocity follows it.
            ball.turbo = 1f + (ball.turbo - 1f) * (float) Math.exp(-dt / TURBO_DECAY_S);
            if (ball.turbo < 1.01f) ball.turbo = 1f;
        }
        if (RALLY_HEAT_S > 0f) {
            float seconds = (System.currentTimeMillis() - rallyStartMs) / 1000f;
            ball.heat = seconds <= RALLY_HEAT_S ? 1f
                    : Math.min(RALLY_HEAT_MAX, 1f + (seconds - RALLY_HEAT_S) * RALLY_HEAT_RATE);
        }
        if (ball.turbo > 1f || ball.heat > 1f) {
            ball.speed = Math.min(maxSpeed * TURBO_MAX * RALLY_HEAT_MAX,
                    rallySpeed * ball.turbo * ball.heat);
            float v = (float) Math.hypot(ball.vx, ball.vy);
            if (v > 1f) {
                ball.vx *= ball.speed / v;
                ball.vy *= ball.speed / v;
            }
        }
        if (ball.delay > 0f) {
            // A ball that has just been thrown off the other one waits its beat where it
            // was born. It is on the court and it is visible; it is simply not travelling.
            ball.delay -= dt;
            ball.prevX = ball.x;
            ball.prevY = ball.y;
            return false;
        }
        if (curveEnabled && ball.spin != 0f) {
            // Magnus, cheaply: rotate the velocity vector instead of adding a force.
            // Rotation preserves speed, so the ball never gains energy from spinning.
            float angle = ball.spin * dt;
            float c = (float) Math.cos(angle);
            float s = (float) Math.sin(angle);
            float nvx = ball.vx * c - ball.vy * s;
            float nvy = ball.vx * s + ball.vy * c;
            if (Math.abs(nvy) < Math.abs(nvx) * CURVE_GUARD) {   // never curl into a stall
                ball.vx = nvx;
                ball.vy = nvy;
                ball.spinPhase += angle * 26f;
            } else {
                ball.spin = 0f;
            }
            ball.spin *= (float) Math.exp(-SPIN_DECAY * dt);
            if (Math.abs(ball.spin) < 0.02f) ball.spin = 0f;   // snap: exponential decay never lands

            if (BuildConfig.DEBUG) {
                long now = System.currentTimeMillis();
                if (now - lastSpinLog > 250) {
                    lastSpinLog = now;
                    double deg = Math.toDegrees(Math.atan2(ball.vy, ball.vx * (ball.vx < 0 ? -1 : 1)));
                    log(String.format(Locale.US, "PONG_CURVE_SAMPLE heading=%.1f spin=%.2f",
                            ball.vx < 0 ? 180 - deg : deg, ball.spin));
                }
            }
        }

        ball.prevX = ball.x;
        ball.prevY = ball.y;
        ball.x += ball.vx * dt;
        ball.y += ball.vy * dt;

        if (ball.y - ballR < wallTop) {
            ball.y = wallTop + ballR;
            ball.vy = Math.abs(ball.vy);
            sounds.wall();
            log("PONG_SFX wall");
        } else if (ball.y + ballR > wallBottom) {
            ball.y = wallBottom - ballR;
            ball.vy = -Math.abs(ball.vy);
            sounds.wall();
            log("PONG_SFX wall");
        }

        // Items are swept, not point-tested: a turbo ball covers more than an item's
        // diameter in one frame, and an item that can be missed by going too fast is a
        // lottery rather than a target.
        if (ballCrossedItem(ball.prevX, ball.prevY, ball.x, ball.y)) takeItem(ball);

        // Left paddle: the instant the ball's left edge crosses the paddle face.
        float leftFace = leftPaddleX + paddleW;
        if (ball.vx < 0 && ball.prevX - ballR >= leftFace && ball.x - ballR <= leftFace) {
            float span = (ball.prevX - ballR) - (ball.x - ballR);
            float t = span > 0 ? (ball.prevX - ballR - leftFace) / span : 0f;
            float yAt = ball.prevY + (ball.y - ball.prevY) * t;
            if (yAt >= leftY - paddleH / 2f - ballR * 0.5f
                    && yAt <= leftY + paddleH / 2f + ballR * 0.5f) {
                bounce(ball, true, yAt);
            }
        }

        // Right paddle.
        float rightFace = rightPaddleX;
        if (ball.vx > 0 && ball.prevX + ballR <= rightFace && ball.x + ballR >= rightFace) {
            float span = (ball.x + ballR) - (ball.prevX + ballR);
            float t = span > 0 ? (rightFace - (ball.prevX + ballR)) / span : 0f;
            float yAt = ball.prevY + (ball.y - ball.prevY) * t;
            if (yAt >= rightY - paddleH / 2f - ballR * 0.5f
                    && yAt <= rightY + paddleH / 2f + ballR * 0.5f) {
                bounce(ball, false, yAt);
            }
        }

        ball.trailX[ball.trailHead] = ball.x;
        ball.trailY[ball.trailHead] = ball.y;
        ball.trailHead = (ball.trailHead + 1) % ball.trailX.length;
        if (ball.trailCount < ball.trailX.length) ball.trailCount++;

        if (ball.x + ballR < -w * 0.02f) {
            scoreRight++;
            sounds.miss();
            logEnd("left", ball);
            afterPoint(-1);
            return true;
        } else if (ball.x - ballR > w + w * 0.02f) {
            scoreLeft++;
            sounds.miss();
            logEnd("right", ball);
            afterPoint(1);
            return true;
        }
        return false;
    }

    /** What ended the rally, and how long it lasted: the two numbers this tuning is for. */
    private void logEnd(String loser, Ball ball) {
        int side = loser.equals("left") ? 0 : 1;
        log(String.format(Locale.US,
                "PONG_END lost=%s balls=%d hit=%d sec=%.1f pace=%d frozen=%d poisoned=%d"
                        + " turbo=%.2f split=%d",
                loser, ballCount, rallyHits, (System.currentTimeMillis() - rallyStartMs) / 1000f,
                Math.round(rallySpeed),
                effectActive(frozenUntil, side) ? 1 : 0,
                effectActive(poisonedUntil, side) ? 1 : 0,
                ball.turbo, splitThisRally ? 1 : 0));
        log(String.format(Locale.US, "PONG_POINT lost=%s balls=%d", loser, ballCount));
    }

    /** Every ball in the rally. The first one to end the point stops the frame. */
    private void stepBall(float dt) {
        for (int i = 0; i < ballCount; i++) {
            if (stepOneBall(balls[i], dt)) return;
        }
    }

    /**
     * Reflect off a paddle. Where the ball lands along the paddle sets the angle, so
     * an edge hit leaves steeply and a centre hit leaves flat; every hit also adds a
     * little speed, which is what turns a long rally into a race.
     */
    private void bounce(Ball ball, boolean leftSide, float yAt) {
        float centre = leftSide ? leftY : rightY;
        float offset = (yAt - centre) / (paddleH / 2f);
        offset = Math.max(-1f, Math.min(1f, offset));

        rallyHits++;
        rallySpeed = Math.min(maxSpeed * PACE_CAP, rallySpeed * PACE_CLIMB);
        ball.speed = Math.min(maxSpeed * TURBO_MAX * RALLY_HEAT_MAX,
                rallySpeed * ball.turbo * ball.heat);
        /* A rally between two equal paddles is deterministic, and a deterministic system
           carrying two balls can settle into a cycle that repeats forever - the same two
           shots, the same two returns, no point. A degree of noise on every contact is
           enough to break the cycle, and is invisible as a change of play: 1.2 degrees
           over a full court is about half a paddle's width. */
        float angle = offset * (float) (Math.PI * 0.34)    // up to ±61°
                + (rng.nextFloat() * 2f - 1f) * CONTACT_JITTER;
        float dir = leftSide ? 1f : -1f;

        ball.vx = dir * ball.speed * (float) Math.cos(angle);
        ball.vy = ball.speed * (float) Math.sin(angle);

        ball.x = leftSide ? leftPaddleX + paddleW + ballR : rightPaddleX - ballR;
        ball.y = yAt;

        if (curveEnabled) {
            // The ball takes ball.spin from how the paddle was travelling: swipe down and it
            // bends down. The sign flips by side because "down" is the same direction
            // for both players but opposite along the ball's travel.
            float paddleVy = recentSwing(leftSide);
            float norm = Math.max(1f, h * SPIN_REF);
            float signed = Math.max(-1f, Math.min(1f, paddleVy / norm));
            ball.spin = signed * SPIN_MAX * (leftSide ? 1f : -1f);
            log(String.format(Locale.US, "PONG_SPIN %.2f paddleVy=%.0f", ball.spin, paddleVy));
        } else {
            ball.spin = 0f;
        }

        // The item's effect lands on the hand that touches the ball, which is the
        // opponent of the player whose shot collected it.
        int side = leftSide ? 0 : 1;
        if (ball.carriesFreeze) {
            frozenUntil[side] = System.currentTimeMillis() + FROZEN_MS;
            ball.carriesFreeze = false;
            log("PONG_FROZEN side=" + (leftSide ? "left" : "right"));
        }
        if (ball.carriesPoison) {
            poisonedUntil[side] = System.currentTimeMillis() + POISON_MS;
            ball.carriesPoison = false;
            log("PONG_POISON side=" + (leftSide ? "left" : "right"));
        }

        sounds.paddle(ball.speed, maxSpeed);
        log(String.format(Locale.US,
                "PONG_HIT side=%s speed=%.0f offset=%.2f angle=%.1f PONG_SFX paddle",
                leftSide ? "left" : "right", ball.speed, offset, Math.toDegrees(angle)));
    }

    /** Nothing on the court for a while after an item leaves: an item is an event. */
    private long quietPeriod() {
        return ITEM_QUIET_MIN_MS
                + (long) (rng.nextFloat() * (ITEM_QUIET_MAX_MS - ITEM_QUIET_MIN_MS));
    }

    /**
     * Drops one item somewhere in the middle of the court, clear of the walls and of the
     * centre line, where every rally starts. Random type, random place: a fixed spawn
     * would make the same shot good every time.
     */
    private void spawnItem() {
        int total = 0;
        for (int w : ITEM_WEIGHTS) total += w;
        int roll = rng.nextInt(Math.max(1, total));
        itemType = 0;
        for (int i = 0; i < ITEM_WEIGHTS.length; i++) {
            roll -= ITEM_WEIGHTS[i];
            if (roll < 0) { itemType = i; break; }
        }
        itemR = h * ITEM_RADIUS;
        float xMin = w * 0.16f;
        float xMax = w * 0.84f;
        float yMin = wallTop + itemR * 1.7f;
        float yMax = wallBottom - itemR * 1.7f;
        for (int attempt = 0; attempt < 32; attempt++) {
            itemX = xMin + rng.nextFloat() * (xMax - xMin);
            itemY = yMin + rng.nextFloat() * (yMax - yMin);
            if (Math.abs(itemX - w / 2f) > itemR * 2.2f) break;   // not sitting on the net
        }
        // An item nobody can reach is furniture: it goes away after a while, and the court
        // rests before the next one.
        itemExpiresAt = System.currentTimeMillis() + ITEM_LIFETIME_MS;
        log("PONG_ITEM_SPAWN type=" + ITEM_NAMES[itemType]);
    }

    /** True when the segment the ball travelled this frame passed over the item. */
    private boolean ballCrossedItem(float x0, float y0, float x1, float y1) {
        if (itemType < 0) return false;
        float dx = x1 - x0;
        float dy = y1 - y0;
        float len2 = dx * dx + dy * dy;
        float t = len2 <= 0f ? 0f : ((itemX - x0) * dx + (itemY - y0) * dy) / len2;
        t = Math.max(0f, Math.min(1f, t));
        float cx = x0 + dx * t - itemX;
        float cy = y0 + dy * t - itemY;
        float reach = itemR + ballR;
        return cx * cx + cy * cy <= reach * reach;
    }

    /**
     * The ball ran over an item. Frozen and poison stay on the ball until someone touches
     * it; turbo is the ball itself, and applies at once.
     */
    private void takeItem(Ball ball) {
        int type = itemType;
        itemType = -1;
        itemRespawnAt = System.currentTimeMillis() + quietPeriod();
        switch (type) {
            case ITEM_FROZEN:
                ball.carriesFreeze = true;
                break;
            case ITEM_POISON:
                ball.carriesPoison = true;
                break;
            case ITEM_SPLIT:
                splitBall(ball);
                break;
            case ITEM_TURBO:
                // The ceiling has to move with it: every paddle hit clamps the ball back
                // to the normal maximum, so a turbo that only raised the speed would be
                // erased by the next return.
                // The paddle does not get faster with it: the ball is the thing that
                // moved, and the hand opposite has to deal with the difference.
                ball.turbo = Math.min(TURBO_MAX, ball.turbo * TURBO_FACTOR);
                ball.speed = Math.min(maxSpeed * TURBO_MAX * RALLY_HEAT_MAX,
                rallySpeed * ball.turbo * ball.heat);
                break;
            default:
                break;
        }
        sounds.wall();
        log("PONG_ITEM type=" + ITEM_NAMES[type] + " by=" + (ball.vx > 0 ? "left" : "right")
                + (type == ITEM_TURBO ? String.format(Locale.US, " mult=%.2f", ball.turbo) : ""));
    }

    /**
     * A second ball, thrown twelve degrees off the first each way. They leave at the same
     * pace and diverge, which is the whole point: one paddle cannot stand in two places,
     * and the point goes to whoever first lets EITHER ball past them.
     */
    private void splitBall(Ball source) {
        if (ballCount >= MAX_BALLS) return;
        Ball twin = balls[ballCount++];
        twin.copyFrom(source);
        boolean wasTurbo = source.turbo > 1f;
        // The turbo item sped up ONE ball. Splitting it does not double the gift, and the
        // pair runs at the rally pace the hands are already playing at.
        twin.turbo = 1f;
        source.turbo = 1f;
        twin.delay = SPLIT_DELAY_S;
        source.speed = rallySpeed;
        twin.speed = rallySpeed * SPLIT_TWIN_PACE;
        float speed = rallySpeed;
        float heading = (float) Math.atan2(source.vy, source.vx);
        float spread = (float) Math.toRadians(12);
        source.vx = (float) (Math.cos(heading - spread) * speed);
        source.vy = (float) (Math.sin(heading - spread) * speed);
        twin.vx = (float) (Math.cos(heading + spread) * speed * SPLIT_TWIN_PACE);
        twin.vy = (float) (Math.sin(heading + spread) * speed * SPLIT_TWIN_PACE);
        twin.x = source.x;
        twin.y = Math.max(wallTop + ballR, Math.min(wallBottom - ballR, source.y));
        splitThisRally = true;
        log("PONG_SPLIT balls=" + ballCount + " pace=" + Math.round(rallySpeed)
                + " turbo=" + (wasTurbo ? 1 : 0)
                + " score=" + scoreLeft + "-" + scoreRight);
    }

    /**
     * Picks the shot the computer will play. Each candidate fixes a contact offset and a
     * swing direction; both are flown to the far face with the ball's own physics —
     * rotation, decay and the stall guard included, so a shot whose curve would die mid
     * flight is planned as the straight ball it becomes. The winner is the one that leaves
     * the opponent the most ground to cover beyond what their own speed allows.
     */
    private float planShot(boolean right, float intercept, Ball ball) {
        int idx = right ? 1 : 0;
        float opponentY = right ? leftY : rightY;
        float oppSpeed = maxSpeed * SPEED_FACTOR[difficulty];
        float maxBend = achievableBend();
        float bestScore = -Float.MAX_VALUE;
        float bestContact = Math.max(wallTop + paddleH / 2f,
                Math.min(wallBottom - paddleH / 2f, intercept));
        float bestOffset = 0f;
        float bestBend = 0f;
        float bestArrival = intercept;
        float bestMargin = 0f;

        for (float offset : SHOT_OFFSETS) {
            float contact = intercept - offset * paddleH / 2f;
            if (contact < wallTop + paddleH / 2f || contact > wallBottom - paddleH / 2f) {
                continue;                       // the paddle has no room to stand there
            }
            for (float bendScale : SHOT_BENDS) {
                if (!curveEnabled && bendScale != 0f) continue;
                float bend = bendScale * maxBend;
                float[] shot = simulateShot(ball, !right, contact, offset, bend);
                if (shot == null) continue;

                // What the opponent can cover in the flight time, plus the reach of a
                // paddle and the ball's radius. Anything beyond that is a winner; short
                // of it, the shot still wins if it makes them run furthest.
                float reach = oppSpeed * shot[1] + paddleH / 2f + ballR;
                float margin = Math.abs(shot[0] - opponentY) - reach;
                // Bend is worth a good deal on top: a curving ball is harder to read
                // than a flat one even when it arrives at the same place.
                //
                // In the demo it is worth much more. A hook flies a longer path, and a
                // longer path gives the opponent more time to cross, so against an equal
                // opponent the straight ball is always the better tennis. In an
                // exhibition the shot worth watching is the shot worth playing, and the
                // demo has no score to protect.
                float style = mode == MODE_DEMO ? 400f : 20f;
                // Running the ball over an item is worth a detour: the effect lands on
                // the other paddle, and a frozen or poisoned opponent is a point.
                float itemBonus = shot[2] > 0.5f ? 260f : 0f;
                float score = margin + Math.abs(bend) * style + itemBonus;
                if (score > bestScore) {
                    bestScore = score;
                    bestContact = contact;
                    bestOffset = offset;
                    bestBend = bend;
                    bestArrival = shot[0];
                    bestMargin = margin;
                }
            }
        }

        plannedOffset[idx] = bestOffset;
        plannedBend[idx] = bestBend;
        plannedContact[idx] = bestContact;

        if (BuildConfig.DEBUG) {
            long now = System.currentTimeMillis();
            if (now - lastPlanLog > 900) {
                lastPlanLog = now;
                log(String.format(Locale.US,
                        "PONG_PLAN side=%s offset=%.2f bend=%.2f aim=%.0f opp=%.0f margin=%.0f",
                        right ? "right" : "left", bestOffset, bestBend, bestArrival,
                        opponentY, bestMargin));
            }
        }
        return bestContact;
    }

    /** The strongest bend this paddle can put on the ball at the current speed. */
    private float achievableBend() {
        float speed = maxSpeed * SPEED_FACTOR[difficulty];
        float reference = Math.max(1f, h * SPIN_REF);
        return SPIN_MAX * Math.min(1f, speed / reference);
    }

    /**
     * Flies one candidate shot to the far face and reports {arrivalY, flightSeconds}.
     * A mirror of the live ball: rotate the velocity, guard against stalling the curl,
     * decay the spin, bounce off the walls. Null if it does not arrive within four
     * seconds, which only happens for a slow ball in a very wide court.
     */
    private float[] simulateShot(Ball ball, boolean leftSide, float contactY,
                                 float offset, float bend) {
        float speed = Math.min(maxSpeed * PACE_CAP, rallySpeed * PACE_CLIMB);
        speed = Math.min(maxSpeed * TURBO_MAX * RALLY_HEAT_MAX, speed * ball.turbo * ball.heat);
        float angle = offset * (float) (Math.PI * 0.34);
        float dir = leftSide ? 1f : -1f;
        float vx = dir * speed * (float) Math.cos(angle);
        float vy = speed * (float) Math.sin(angle);
        float x = leftSide ? leftPaddleX + paddleW + ballR : rightPaddleX - ballR;
        float y = contactY;
        // Bounce stores spin with a per-side sign flip; bend keeps one meaning for both
        // paddles: positive bends the ball down the screen.
        float s = bend * (leftSide ? 1f : -1f);
        float face = leftSide ? rightPaddleX - ballR : leftPaddleX + paddleW + ballR;
        float step = 1f / 60f;
        boolean crossedItem = false;

        for (int i = 0; i < 240; i++) {
            float ang = s * step;
            float c = (float) Math.cos(ang);
            float sn = (float) Math.sin(ang);
            float nvx = vx * c - vy * sn;
            float nvy = vx * sn + vy * c;
            if (Math.abs(nvy) < Math.abs(nvx) * CURVE_GUARD) {
                vx = nvx;
                vy = nvy;
            } else {
                s = 0f;                         // same stall guard the live ball uses
            }
            s *= (float) Math.exp(-SPIN_DECAY * step);

            float fromX = x;
            float fromY = y;
            x += vx * step;
            y += vy * step;
            if (y - ballR < wallTop) {
                y = wallTop + ballR;
                vy = Math.abs(vy);
            } else if (y + ballR > wallBottom) {
                y = wallBottom - ballR;
                vy = -Math.abs(vy);
            }
            if (!crossedItem && ballCrossedItem(fromX, fromY, x, y)) crossedItem = true;
            if (leftSide ? x >= face : x <= face) {
                return new float[]{y, (i + 1) * step, crossedItem ? 1f : 0f};
            }
        }
        return null;
    }

    /**
     * The ball this paddle has to deal with first: incoming, soonest arrival first. With
     * one ball it is simply that ball; after a split the paddle plays the one that will
     * beat it soonest and accepts that the other one is somebody else's problem.
     */
    private Ball threat(boolean right) {
        Ball best = null;
        float soonest = Float.MAX_VALUE;
        float face = right ? rightPaddleX - ballR : leftPaddleX + paddleW + ballR;
        for (int i = 0; i < ballCount; i++) {
            Ball b = balls[i];
            boolean incoming = right ? b.vx > 0 : b.vx < 0;
            if (!incoming) continue;
            float t = Math.abs(face - b.x) / Math.max(1f, Math.abs(b.vx));
            if (t < soonest) {
                soonest = t;
                best = b;
            }
        }
        return best;
    }

    /** Seconds until the ball reaches the face this paddle defends; negative if it won't. */
    private float timeToContact(Ball ball, boolean right) {
        boolean incoming = right ? ball.vx > 0 : ball.vx < 0;
        if (!incoming) return -1f;
        float face = right ? rightPaddleX - ballR : leftPaddleX + paddleW + ballR;
        return Math.abs(face - ball.x) / Math.max(1f, Math.abs(ball.vx));
    }

    private void stepComputer(float dt, boolean right) {
        long now = System.currentTimeMillis();
        long lastThink = right ? lastAiThinkRight : lastAiThink;
        if (now - lastThink >= REACTION_MS[difficulty]) {
            if (right) {
                lastAiThinkRight = now;
                aiTargetYRight = aimTarget(true);
            } else {
                lastAiThink = now;
                aiTargetY = aimTarget(false);
            }
        }

        float target = right ? aiTargetYRight : aiTargetY;
        float speed = maxSpeed * SPEED_FACTOR[difficulty];
        // A frozen paddle keeps its plans and loses its legs.
        if (effectActive(frozenUntil, right ? 1 : 0)) speed *= FROZEN_PACE;

        // A hand does not sit beside the ball and then nudge it: it waits, then swings
        // through. Parking a fraction of a paddle behind the contact point and releasing
        // at the last moment is what puts velocity on the paddle as the ball arrives, and
        // velocity at contact is the whole input to the spin. Without it the computer
        // meets every ball dead still and the ball never curves.
        Ball ball = threat(right);
        float planned = plannedBend[right ? 1 : 0];
        float sweep = Math.abs(planned) < 0.05f ? 0f : Math.signum(planned);
        if (curveEnabled && sweep != 0f && ball != null) {
            float t = timeToContact(ball, right);
            if (t > 0f) {
                // The swing is chosen by the planner, so the park is on the far side of
                // it: swing down at the ball and the paddle waits above it.
                float wind = paddleH * 0.45f;
                float strikeTime = wind / Math.max(1f, speed);
                if (t > strikeTime * 1.15f) {
                    target = target - sweep * wind;
                }
            }
        }

        float maxStep = speed * dt;
        float diff = target - (right ? rightY : leftY);
        if (Math.abs(diff) > maxStep) {
            if (right) rightY += Math.signum(diff) * maxStep;
            else leftY += Math.signum(diff) * maxStep;
        } else {
            if (right) rightY = target;
            else leftY = target;
        }
        clampPaddle(right);
    }

    /**
     * Where the computer wants its paddle to be. What separates the levels is not how
     * fast it reacts but how much it knows and how promptly it commits: EASY predicts a
     * straight line and reconsiders four times a second, IMPOSSIBLE knows the truth and
     * also chooses where to send the ball back.
     */
    private float aimTarget(boolean right) {
        // With two balls on the court the paddle can only be in one place, so it plays
        // the one that arrives first. Between shots a person drifts back to the middle.
        Ball ball = threat(right);
        if (ball == null) {
            // The two beginner levels wander back toward the middle between shots
            // instead of holding a guard position; that is what makes them beatable.
            return difficulty <= NORMAL ? h / 2f : (right ? rightY : leftY);
        }

        float face = right ? rightPaddleX - ballR : leftPaddleX + paddleW + ballR;
        // EASY never reads ball.spin; NORMAL and HARD read it once the ball is past the net,
        // which is roughly when a person would have seen the bend develop.
        int level = difficulty;
        boolean readsSpin = level == IMPOSSIBLE
                || (level >= NORMAL && ball.x > w * 0.5f);

        float intercept;
        if (curveEnabled && ball.spin != 0f && readsSpin) {
            intercept = predictWithCurve(ball, face, right);
        } else {
            float time = (face - ball.x) / ball.vx;
            intercept = time > 0 ? ball.y + ball.vy * time : ball.y;
        }
        intercept = foldIntoCourt(intercept);

        // Misjudgement, worse the faster the ball is travelling.
        float sigma = AIM_SIGMA[level] * h
                * Math.min(2f, ball.speed / Math.max(1f, baseSpeed));
        // Poisoned hands: the same shot, aimed badly. EASY already misjudges; poison
        // multiplies whatever it has rather than replacing it.
        if (effectActive(poisonedUntil, right ? 1 : 0)) sigma = sigma * POISON_SIGMA + h * POISON_ERROR;
        if (sigma > 0f) {
            intercept += (float) rng.nextGaussian() * sigma;
        }

        // Attack: choose the shot first, then stand where it requires. Meeting the ball
        // off-centre and taking whatever angle came out of it put the ball back beside
        // the other paddle as often as not, which is a rally nobody has to run for.
        float contact = planShot(right, intercept, ball);
        return Math.max(wallTop + paddleH / 2f,
                Math.min(wallBottom - paddleH / 2f, contact));
    }

    /**
     * Runs the ball's own physics forward to the computer's face. A straight-line
     * prediction would be beaten by every spinning ball, which would make curveball
     * mode trivial; this keeps the opponent honest without giving it extra speed.
     */
    private float predictWithCurve(Ball ball, float face, boolean movingRight) {
        float x = ball.x;
        float y = ball.y;
        float vx = ball.vx;
        float vy = ball.vy;
        float s = ball.spin;
        float step = 1f / 60f;

        for (int i = 0; i < 240; i++) {
            float ang = s * step;
            float c = (float) Math.cos(ang);
            float sn = (float) Math.sin(ang);
            float nvx = vx * c - vy * sn;
            float nvy = vx * sn + vy * c;
            if (Math.abs(nvy) < Math.abs(nvx) * CURVE_GUARD) {
                vx = nvx;
                vy = nvy;
            } else {
                s = 0f;                       // the same stall guard the real ball uses
            }
            s *= (float) Math.exp(-SPIN_DECAY * step);

            x += vx * step;
            y += vy * step;

            if (y - ballR < wallTop) {
                y = wallTop + ballR;
                vy = Math.abs(vy);
            } else if (y + ballR > wallBottom) {
                y = wallBottom - ballR;
                vy = -Math.abs(vy);
            }
            boolean reached = movingRight ? (vx > 0 && x + ballR >= face)
                                          : (vx < 0 && x - ballR <= face);
            if (reached) return y;
        }
        return y;
    }

    /** Predicted paths that hit a wall come back: mirror y until it sits in the court. */
    private float foldIntoCourt(float y) {
        float lo = wallTop + ballR;
        float hi = wallBottom - ballR;
        for (int i = 0; i < 8; i++) {
            if (y < lo) y = 2 * lo - y;
            else if (y > hi) y = 2 * hi - y;
            else break;
        }
        return Math.max(lo, Math.min(hi, y));
    }

    private void clampPaddle(boolean right) {
        float lo = wallTop + paddleH / 2f;
        float hi = wallBottom - paddleH / 2f;
        if (hi < lo) hi = lo;
        if (right) rightY = Math.max(lo, Math.min(hi, rightY));
        else leftY = Math.max(lo, Math.min(hi, leftY));
    }

    /* ------------------------------------------------------------------- input */

    /**
     * Screen touches become court coordinates. In portrait the court is drawn turned a
     * quarter turn, so a finger's x is the court's depth and its y is along the court.
     */
    private float courtX(float x, float y) {
        return portraitScreen ? y : x;
    }

    private float courtY(float x, float y) {
        return portraitScreen ? h - x : y;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int index = e.getActionIndex();
                float x = e.getX(index);
                float y = e.getY(index);

                if (state == MENU) {
                    if (cpuButton.contains(x, y)) {
                        startMatch(MODE_VS_CPU);
                    } else if (twoButton.contains(x, y)) {
                        startMatch(MODE_TWO);
                    } else if (demoButton.contains(x, y)) {
                        startMatch(MODE_DEMO);
                    } else if (tapDifficulty(x, y)) {
                        // handled
                    } else if (curveButton.contains(x, y)) {
                        curveEnabled = !curveEnabled;
                        prefs.edit().putBoolean("curve", curveEnabled).apply();
                        log("PONG_CURVE " + (curveEnabled ? "on" : "off"));
                    }
                    invalidate();
                    return true;
                }
                if (state == OVER) {
                    state = MENU;
                    resetBallToCentre();
                    invalidate();
                    return true;
                }
                if (state == PAUSED) {
                    state = pausedFrom != -1 ? pausedFrom : MENU;
                    pausedFrom = -1;
                    invalidate();
                    return true;
                }

                int id = e.getPointerId(index);
                if (mode == MODE_DEMO) {
                    // Nobody holds a paddle here, so a touch is only ever "I have seen
                    // enough" — leaving the demo needs no hidden gesture.
                    state = MENU;
                    resetBallToCentre();
                    invalidate();
                    return true;
                }
                if (mode == MODE_TWO) {
                    if (courtX(x, y) < w / 2f) {
                        leftPointer = id;
                        humanTargetLeft = clampY(courtY(x, y));
                    } else {
                        rightPointer = id;
                        humanTargetRight = clampY(courtY(x, y));
                    }
                } else {
                    // The human holds the right-hand paddle, so any touch moves it: with
                    // only one player there is nothing else on screen to touch.
                    rightPointer = id;
                    humanTargetRight = clampY(courtY(x, y));
                }
                return true;
            }

            case MotionEvent.ACTION_MOVE: {
                for (int i = 0; i < e.getPointerCount(); i++) {
                    int id = e.getPointerId(i);
                    float cy = clampY(courtY(e.getX(i), e.getY(i)));
                    if (id == leftPointer) humanTargetLeft = cy;
                    else if (id == rightPointer) humanTargetRight = cy;
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int id = e.getPointerId(e.getActionIndex());
                if (id == leftPointer) leftPointer = -1;
                if (id == rightPointer) rightPointer = -1;
                return true;
            }

            case MotionEvent.ACTION_CANCEL: {
                leftPointer = -1;
                rightPointer = -1;
                return true;
            }
        }
        return super.onTouchEvent(e);
    }

    private boolean tapDifficulty(float x, float y) {
        for (int i = 0; i < diffPills.length; i++) {
            if (diffPills[i].contains(x, y)) {
                difficulty = i;
                prefs.edit().putInt("difficulty", difficulty).apply();
                log("PONG_DIFF " + LEVEL_NAMES[i]);
                return true;
            }
        }
        return false;
    }

    private float clampY(float y) {
        float lo = wallTop + paddleH / 2f;
        float hi = wallBottom - paddleH / 2f;
        if (hi < lo) hi = lo;
        return Math.max(lo, Math.min(hi, y));
    }

    /* ------------------------------------------------------------------ loop */

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running) return;
        if (lastFrameNanos == 0) lastFrameNanos = frameTimeNanos;
        float dt = (frameTimeNanos - lastFrameNanos) / 1_000_000_000f;
        lastFrameNanos = frameTimeNanos;
        if (dt > 0.05f) dt = 0.05f;   // a stalled frame must not teleport the ball

        update(dt);
        invalidate();
        maybeCaptureFrame();
        choreographer.postFrameCallback(this);
    }

    private void startLoop() {
        if (running) return;
        running = true;
        lastFrameNanos = 0;
        choreographer.postFrameCallback(this);
    }

    private void stopLoop() {
        running = false;
        choreographer.removeFrameCallback(this);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        startLoop();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopLoop();
        super.onDetachedFromWindow();
    }

    public void onPauseGame() {
        if (state == PLAY || state == SERVE) {
            pausedFrom = state;
            state = PAUSED;
        }
        stopLoop();
        invalidate();
    }

    /**
     * Coming back does not silently restart the rally: the ball would be moving again
     * before the players had looked up, which is how you lose a point you never saw.
     * The loop restarts so the PAUSED screen can repaint, and a tap resumes the exact
     * phase (serve or rally) that was interrupted.
     */
    public void onResumeGame() {
        startLoop();
    }

    public void release() {
        stopLoop();
        sounds.release();
    }

    /**
     * Debug builds only. The test device never presents its framebuffer, so the view
     * rasterises a frame itself when asked: touching capture.req in the app's external
     * files directory writes frame-<time>.png beside it. Inert in a release build.
     */
    private void maybeCaptureFrame() {
        if (!BuildConfig.DEBUG) return;
        long now = System.currentTimeMillis();
        if (now - lastCaptureCheck < 400) return;
        lastCaptureCheck = now;

        File dir = getContext().getExternalFilesDir(null);
        if (dir == null) return;
        File request = new File(dir, "capture.req");
        if (!request.exists()) return;
        //noinspection ResultOfMethodCallIgnored
        request.delete();

        File out = new File(dir, "frame-" + now + ".png");
        Bitmap frame = Bitmap.createBitmap(getWidth(), getHeight(), Bitmap.Config.ARGB_8888);
        try (FileOutputStream stream = new FileOutputStream(out)) {
            draw(new Canvas(frame));
            frame.compress(Bitmap.CompressFormat.PNG, 100, stream);
            log("PONG_CAPTURE " + out.getAbsolutePath());
        } catch (IOException e) {
            log("PONG_CAPTURE_FAIL " + e);
        } finally {
            frame.recycle();
        }
    }

    private void log(String message) {
        android.util.Log.d("PONG", message);
    }

    /* ------------------------------------------------------------------ drawing */

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        if (state == MENU) {
            drawBackdrop(canvas, menuW, menuH);
            drawMenuCourt(canvas);
            drawMenu(canvas);
            return;
        }

        beginCourt(canvas);
        drawBackdrop(canvas, w, h);
        drawCourt(canvas);
        if (state == PLAY || state == SERVE) drawItems(canvas);
        drawPaddles(canvas);
        if (state == PLAY || state == SERVE || state == PAUSED) {
            for (int i = 0; i < ballCount; i++) drawBall(canvas, balls[i]);
        }
        endCourt(canvas);

        if (state == PAUSED) drawPaused(canvas);
        if (state == OVER) drawOver(canvas);

        // Drawn last, in the court's own frame: lives sit at the very edge and must stay
        // readable through the pause wash and the end-of-match overlay.
        beginCourt(canvas);
        drawLives(canvas);
        endCourt(canvas);

        // A spectator needs one instruction: how to leave. It fades after the opening
        // seconds, because a permanent caption would sit on the paddles it describes.
        if (mode == MODE_DEMO && state != OVER
                && state != SERVE                       // the countdown is the message now
                && System.currentTimeMillis() < demoHintUntil) {
            float hw = menuW * 0.34f;
            float hh = typeU * 0.075f;
            paint.setColor(0xCC070A0E);
            rect.set(menuW / 2f - hw, menuH * 0.5f - hh, menuW / 2f + hw, menuH * 0.5f + hh);
            canvas.drawRoundRect(rect, hh, hh, paint);
            text.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            text.setTextAlign(Paint.Align.CENTER);
            text.setColor(0xDDF4F7FA);
            fittedText(canvas, "CPU vs CPU \u00b7 tap to exit", menuW / 2f,
                    menuH * 0.5f + typeU * 0.012f, typeU * 0.034f, hw * 1.8f);
        }
    }

    /**
     * The court is drawn in its own coordinates — a wide field, one paddle at each end.
     * In portrait those coordinates are turned a quarter turn onto the screen, so the
     * field keeps exactly the shape it had in landscape and simply runs up the phone.
     */
    private void beginCourt(Canvas canvas) {
        canvas.save();
        if (portraitScreen) {
            canvas.translate(h, 0f);
            canvas.rotate(90f);
        }
    }

    private void endCourt(Canvas canvas) {
        canvas.restore();
    }

    private void drawBackdrop(Canvas canvas, float bw, float bh) {
        paint.setShader(new LinearGradient(0, 0, 0, bh,
                0xFF0E141B, 0xFF070A0E, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, bw, bh, paint);
        paint.setShader(null);

        // Two soft washes, so which half belongs to whom is obvious at a glance.
        paint.setShader(new RadialGradient(0, bh / 2f, bw * 0.42f,
                new int[]{0x22FFC15E, 0x00FFC15E}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, bw * 0.5f, bh, paint);
        paint.setShader(new RadialGradient(bw, bh / 2f, bw * 0.42f,
                new int[]{0x1E5FE0B0, 0x005FE0B0}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(bw * 0.5f, 0, bw, bh, paint);
        paint.setShader(null);
    }

    private void drawNet(Canvas canvas, int alpha) {
        paint.setColor((alpha << 24) | 0x00FFFFFF);
        float dash = h * 0.028f;
        for (float y = wallTop; y < wallBottom; y += dash * 2f) {
            canvas.drawRoundRect(w / 2f - 1.5f * density, y,
                    w / 2f + 1.5f * density, y + dash,
                    2 * density, 2 * density, paint);
        }
    }

    private void drawCourt(Canvas canvas) {
        drawNet(canvas, 0x22);
        paint.setColor(0x1AFFFFFF);
        canvas.drawRect(0, wallTop - 2 * density, w, wallTop, paint);
        canvas.drawRect(0, wallBottom, w, wallBottom + 2 * density, paint);
    }

    /** On the menu the net only shows where it is not competing with the copy. */
    private void drawMenuCourt(Canvas canvas) {
        paint.setColor(0x10FFFFFF);   // 6% white net
        float dash = menuH * 0.028f;
        for (float y = menuH * 0.060f; y < menuH * 0.905f; y += dash * 2f) {
            canvas.drawRoundRect(menuW / 2f - 1.5f * density, y,
                    menuW / 2f + 1.5f * density, y + dash, 2 * density, 2 * density, paint);
        }

        // Portrait cards run nearly to the edges, so the paddles flank the ball in the
        // gap above them instead of sitting level with the buttons where they would
        // cross the labels. Landscape keeps its old position, level with the cards.
        float menuY = portraitScreen ? menuH * 0.410f : cpuButton.centerY();
        float menuHalf = portraitScreen ? menuH * 0.045f : paddleH / 2f;
        float thumb = density * 160f / 2.54f;
        float padX = menuW * 0.045f + thumb;

        drawPaddle(canvas, padX, menuY, AMBER, menuHalf);
        drawPaddle(canvas, menuW - padX - paddleW, menuY, MINT, menuHalf);

        float menuBallY = menuY;
        float pulse = 0.5f + 0.5f * (float) Math.sin(System.currentTimeMillis() / 420.0);
        paint.setShader(new RadialGradient(menuW / 2f, menuBallY, ballR * 3.4f,
                new int[]{0x55FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
        canvas.drawCircle(menuW / 2f, menuBallY, ballR * 3.4f, paint);
        paint.setShader(null);
        paint.setColor(PAPER);
        canvas.drawCircle(menuW / 2f, menuBallY, ballR * (1f + 0.12f * pulse), paint);
    }

    private void drawPaddles(Canvas canvas) {
        drawPaddle(canvas, leftPaddleX, leftY, AMBER);
        drawPaddle(canvas, rightPaddleX, rightY, MINT);
        // The paddle wears the item that hit it: ice for frozen, a violet that flickers
        // for poison. Frozen showed and poison did not, which made the two effects look
        // like one effect and an invisible one.
        if (effectActive(frozenUntil, 0)) drawFrost(canvas, leftPaddleX, leftY);
        if (effectActive(frozenUntil, 1)) drawFrost(canvas, rightPaddleX, rightY);
        long now = System.currentTimeMillis();
        if (effectActive(poisonedUntil, 0)) drawPoisoned(canvas, leftPaddleX, leftY, now);
        if (effectActive(poisonedUntil, 1)) drawPoisoned(canvas, rightPaddleX, rightY, now);
    }

    /** Purple, and restless: the aim is unsteady, so the mark on the paddle is too. */
    private void drawPoisoned(Canvas canvas, float x, float y, long now) {
        float wobble = 0.5f + 0.5f * (float) Math.sin(now / 70.0);
        // Strong enough to beat the paddle's own colour: a half-transparent violet over
        // mint reads as pale blue, which is exactly the frozen colour it must not be
        // mistaken for.
        paint.setColor(((int) (0xB4 + 0x2C * wobble)) << 24 | 0x009B4DFF);
        rect.set(x, y - paddleH / 2f, x + paddleW, y + paddleH / 2f);
        canvas.drawRoundRect(rect, paddleW / 2f, paddleW / 2f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f * density);
        paint.setColor(0xFFB98CFF);
        canvas.drawRoundRect(rect, paddleW / 2f, paddleW / 2f, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawFrost(Canvas canvas, float x, float y) {
        paint.setColor(0x7728A8FF);
        rect.set(x, y - paddleH / 2f, x + paddleW, y + paddleH / 2f);
        canvas.drawRoundRect(rect, paddleW / 2f, paddleW / 2f, paint);
    }

    /**
     * One item, drawn as a ring with a mark inside: a snowflake for frozen, three drops
     * for poison, a chevron for turbo. Shape first, colour second — the colours are close
     * enough at arm's length that only the mark tells them apart.
     */
    private void drawItems(Canvas canvas) {
        if (itemType < 0) return;
        int colour = ITEM_COLOURS[itemType];
        float pulse = 0.5f + 0.5f * (float) Math.sin(System.currentTimeMillis() / 300.0);
        for (int i = 3; i >= 1; i--) {
            paint.setColor((colour & 0x00FFFFFF) | (0x10 * i << 24));
            canvas.drawCircle(itemX, itemY, itemR + i * 3f * density, paint);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.2f * density);
        paint.setColor(colour);
        canvas.drawCircle(itemX, itemY, itemR * (0.92f + 0.08f * pulse), paint);

        float g = itemR * 0.45f;
        paint.setStrokeWidth(2.0f * density);
        switch (itemType) {
            case ITEM_FROZEN:
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(itemX, itemY, g * 0.30f, paint);
                paint.setStyle(Paint.Style.STROKE);
                canvas.drawLine(itemX - g, itemY, itemX + g, itemY, paint);
                canvas.drawLine(itemX, itemY - g, itemX, itemY + g, paint);
                canvas.drawLine(itemX - g * 0.7f, itemY - g * 0.7f,
                        itemX + g * 0.7f, itemY + g * 0.7f, paint);
                canvas.drawLine(itemX - g * 0.7f, itemY + g * 0.7f,
                        itemX + g * 0.7f, itemY - g * 0.7f, paint);
                break;
            case ITEM_POISON:
                paint.setStyle(Paint.Style.FILL);
                for (int i = -1; i <= 1; i++) {
                    canvas.drawCircle(itemX + i * g * 0.55f, itemY, g * 0.22f, paint);
                }
                break;
            default:
                float d = balls[0].vx >= 0 ? 1f : -1f;
                canvas.drawLine(itemX - d * g * 0.5f, itemY - g * 0.6f,
                        itemX + d * g * 0.5f, itemY, paint);
                canvas.drawLine(itemX + d * g * 0.5f, itemY,
                        itemX - d * g * 0.5f, itemY + g * 0.6f, paint);
                break;
        }
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawPaddle(Canvas canvas, float x, float y, int colour) {
        drawPaddle(canvas, x, y, colour, paddleH / 2f);
    }

    private void drawPaddle(Canvas canvas, float x, float y, int colour, float half) {
        for (int i = 3; i >= 1; i--) {           // glow, widest and faintest first
            paint.setColor((colour & 0x00FFFFFF) | (0x12 * i << 24));
            float grow = i * 3f * density;
            rect.set(x - grow, y - half - grow, x + paddleW + grow, y + half + grow);
            canvas.drawRoundRect(rect, (paddleW / 2f) + grow, (paddleW / 2f) + grow, paint);
        }
        paint.setColor(colour);
        rect.set(x, y - half, x + paddleW, y + half);
        canvas.drawRoundRect(rect, paddleW / 2f, paddleW / 2f, paint);
    }

    private void drawBall(Canvas canvas, Ball ball) {
        // A tapered stroke, not a row of dots: a dotted trail hides a bend, a streak
        // shows it, and the bend is the whole point of the curveball.
        // A spinning ball keeps a longer streak, because an arc only reads as an arc
        // when there is enough of it on screen to see the bend.
        int shown = Math.min(ball.trailCount, Math.abs(ball.spin) > 0.05f ? ball.trailX.length : 22);
        // The ball wears what it is carrying, so the effect is readable before it lands.
        int ballColour = ball.carriesFreeze ? 0xFFAFE4FF
                : ball.carriesPoison ? 0xFFD8B4FF
                : ball.turbo > 1f ? 0xFFFFB27A : PAPER;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 1; i < shown; i++) {
            int a = (ball.trailHead - shown + i - 1 + ball.trailX.length * 2) % ball.trailX.length;
            int b = (ball.trailHead - shown + i + ball.trailX.length * 2) % ball.trailX.length;
            float age = (float) i / shown;
            paint.setColor((((int) (0x66 * age)) << 24) | (ballColour & 0x00FFFFFF));
            paint.setStrokeWidth(ballR * (0.12f + 0.80f * age));
            canvas.drawLine(ball.trailX[a], ball.trailY[a], ball.trailX[b], ball.trailY[b], paint);
        }
        paint.setStyle(Paint.Style.FILL);

        paint.setShader(new RadialGradient(ball.x, ball.y, ballR * 1.7f,
                new int[]{0x66FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
        canvas.drawCircle(ball.x, ball.y, ballR * 1.7f, paint);
        paint.setShader(null);

        paint.setColor(ballColour);
        canvas.drawCircle(ball.x, ball.y, ballR, paint);

        // Two dark pips orbit the ball while it carries ball.spin: the only cue for why the
        // ball is bending, drawn small enough not to read as decoration.
        if (curveEnabled && Math.abs(ball.spin) > 0.02f) {
            paint.setColor(0x55101419);
            for (int i = 0; i < 2; i++) {
                double a = ball.spinPhase + i * Math.PI;
                canvas.drawCircle(ball.x + (float) Math.cos(a) * ballR * 0.52f,
                        ball.y + (float) Math.sin(a) * ballR * 0.52f,
                        ballR * 0.24f, paint);
            }
        }

        if (state == SERVE) drawServePulse(canvas);
    }

    /**
     * The countdown is a ring leaving the ball, three times, one per beat. A circle
     * around the ball needs no orientation: a numeral beside it has to be read, and in
     * portrait the court is turned a quarter turn, so the same "3" sits sideways.
     *
     * The ring starts at its tightest on the beat and fades as it expands, so the tick
     * and the new ring are the same event.
     */
    private void drawServePulse(Canvas canvas) {
        if (serveTimer <= 0f) return;
        float beat = (float) Math.ceil(serveTimer);       // 3, 2, 1
        float within = serveTimer - (beat - 1f);          // 1 at the tick, 0 as the beat ends
        float grow = 1f - Math.max(0f, Math.min(1f, within));

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3.0f * density);
        paint.setColor((((int) (0xD8 * (1f - grow))) << 24) | 0xE8F4FF);
        canvas.drawCircle(balls[0].x, balls[0].y, ballR * (1.4f + 4.4f * grow), paint);

        // A tight, steady glow marks the ball itself between pulses.
        paint.setStrokeWidth(1.8f * density);
        paint.setColor(0x66E8F4FF);
        canvas.drawCircle(balls[0].x, balls[0].y, ballR * 1.28f, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    /**
     * Lives, not a score: seven pips per player, in that player's paddle colour,
     * living in the 1cm strip along their edge. A pip turns grey each time the
     * opponent wins a point, so the count is read as a shape at arm's length
     * instead of a number, and nothing sits over the court the ball crosses.
     */
    private void drawLives(Canvas canvas) {
        // Your lives fall as the *other* player scores.
        drawLifePips(canvas, livesLeftX, WIN_SCORE - scoreRight, AMBER);
        drawLifePips(canvas, livesRightX, WIN_SCORE - scoreLeft, MINT);
    }

    private void drawLifePips(Canvas canvas, float x, int lives, int colour) {
        float d = livesW;                       // one pip fills the strip width
        float gap = d * 0.55f;
        float total = WIN_SCORE * d + (WIN_SCORE - 1) * gap;

        // Keep the column inside the court even on a short screen (16:9 landscape
        // on a small phone leaves less height than the 2340x1080 test device).
        float available = (livesBottom - livesTop) * 0.92f;
        if (total > available) {
            float k = available / total;
            d *= k;
            gap *= k;
            total *= k;
        }

        float cx = x + livesW / 2f;
        float top = (livesTop + livesBottom) / 2f - total / 2f;

        for (int i = 0; i < WIN_SCORE; i++) {
            float cy = top + d / 2f + i * (d + gap);
            // Lit pips stay at the top and grey from the bottom up, so what is
            // left is always the part furthest from a resting thumb.
            paint.setColor(i < lives ? colour : LOST_PIP);
            canvas.drawCircle(cx, cy, d / 2f, paint);
        }
    }

    private void drawMenu(Canvas canvas) {
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        text.setColor(PAPER);
        fittedText(canvas, "PONG", menuW / 2f, menuH * 0.32f, typeU * 0.20f, menuW * 0.92f);

        text.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        text.setColor(0xDDF4F7FA);

        button(canvas, cpuButton, "1 PLAYER", AMBER, AMBER);
        button(canvas, twoButton, "2 PLAYERS", AMBER, MINT);
        button(canvas, demoButton, "CPU vs CPU", MINT, AMBER);

        text.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        text.setColor(0x999FB0C2);
        text.setTextAlign(Paint.Align.CENTER);
        fittedText(canvas, "COMPUTER DIFFICULTY", menuW / 2f, menuH * 0.677f,
                typeU * 0.028f, menuW * 0.9f);
        difficultyRow(canvas);

        curveToggle(canvas);

        text.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        text.setColor(0xCC9FB0C2);
        fittedText(canvas, curveEnabled
                        ? "A moving paddle puts spin on the ball"
                        : "No spin \u00b7 the ball flies straight",
                menuW / 2f, menuH * 0.940f, typeU * 0.038f, menuW * 0.9f);
    }

    /** Four levels, one tap each: no cycling through states to reach the one you want. */
    private void difficultyRow(Canvas canvas) {
        for (int i = 0; i < diffPills.length; i++) {
            RectF r = diffPills[i];
            boolean chosen = i == difficulty;
            float radius = r.height() / 2f;

            paint.setColor(chosen ? 0x2AFFC15E : 0x0DFFFFFF);
            canvas.drawRoundRect(r, radius, radius, paint);

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth((chosen ? 2.5f : 1.5f) * density);
            paint.setColor(chosen ? AMBER : 0x4D6E7F92);
            canvas.drawRoundRect(r, radius, radius, paint);
            paint.setStyle(Paint.Style.FILL);

            text.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            text.setColor(chosen ? AMBER : 0xAA9FB0C2);
            text.setTextAlign(Paint.Align.CENTER);
            fittedText(canvas, LEVEL_NAMES[i], r.centerX(), r.centerY() + typeU * 0.011f,
                    typeU * 0.032f, r.width() * 0.86f);
        }
    }

    /** Curveball on/off. One big target, state in the label and in the colour. */
    private void curveToggle(Canvas canvas) {
        float radius = curveButton.height() / 2f;
        int tint = curveEnabled ? AMBER : 0xFF6E7F92;

        paint.setColor(curveEnabled ? 0x2AFFC15E : 0x14FFFFFF);
        canvas.drawRoundRect(curveButton, radius, radius, paint);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.5f * density);
        paint.setColor(tint);
        canvas.drawRoundRect(curveButton, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);

        text.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        text.setColor(tint);
        text.setTextAlign(Paint.Align.CENTER);
        fittedText(canvas, curveEnabled ? "CURVEBALL \u00b7 ON" : "CURVEBALL \u00b7 OFF",
                curveButton.centerX(), curveButton.centerY() + typeU * 0.015f,
                typeU * 0.042f, curveButton.width() * 0.88f);
    }

    /**
     * Two-player mode is drawn with both paddle colours, because it is the mode where
     * both sides are live — a single colour there would read as "player two".
     */
    private void button(Canvas canvas, RectF r, String label, int colourA, int colourB) {
        float radius = typeU * 0.04f;

        paint.setColor(0x1FFFFFFF);
        canvas.drawRoundRect(r, radius, radius, paint);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3f * density);
        paint.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom,
                colourA, colourB, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(r, radius, radius, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);

        text.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        text.setColor(PAPER);
        text.setTextAlign(Paint.Align.CENTER);
        fittedText(canvas, label, r.centerX(), r.centerY() + typeU * 0.021f,
                typeU * 0.062f, r.width() * 0.88f);
    }

    /**
     * Centred text that shrinks to fit. Portrait is the tight axis: a sentence laid out
     * for a 2340 px landscape height overruns a 1080 px width by a third, and clipping
     * the instruction is worse than reading it a size smaller.
     */
    private void fittedText(Canvas canvas, String s, float cx, float baselineY,
                            float size, float maxWidth) {
        text.setTextSize(size);
        float measured = text.measureText(s);
        if (measured > maxWidth && measured > 0f) {
            text.setTextSize(size * maxWidth / measured);
        }
        canvas.drawText(s, cx, baselineY, text);
    }

    private void drawPaused(Canvas canvas) {
        paint.setColor(0xB0070A0E);
        canvas.drawRect(0, 0, menuW, menuH, paint);
        text.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(PAPER);
        fittedText(canvas, "PAUSED", menuW / 2f, menuH * 0.5f, typeU * 0.10f, menuW * 0.9f);
        text.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        text.setColor(MUTED);
        fittedText(canvas, "Tap to continue", menuW / 2f, menuH * 0.61f,
                typeU * 0.04f, menuW * 0.9f);
    }

    private int colourOf(boolean leftWon) {
        return leftWon ? AMBER : MINT;
    }

    private void drawOver(Canvas canvas) {
        boolean leftWon = scoreLeft > scoreRight;

        // Two players sit at opposite ends of the phone: the amber (left) paddle is the
        // end farthest from an upright screen, so that player reads everything turned
        // 180 degrees and the result is turned to their side when they win. The mint
        // player at the near end reads it upright. One-player keeps it upright always,
        // since the human is the one holding the phone.
        boolean turn = mode == MODE_TWO && leftWon;
        canvas.save();
        if (turn) canvas.rotate(180f, menuW / 2f, menuH / 2f);

        paint.setColor(0xC0070A0E);
        canvas.drawRect(0, 0, menuW, menuH, paint);

        text.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(colourOf(leftWon));
        // Both players see the same words: it is turned to the winner, so it reads
        // "you win" to them and is simply upside down to anyone on the other end.
        String who = mode == MODE_TWO
                ? "YOU WIN!"
                : mode == MODE_DEMO
                        ? (leftWon ? "AMBER WINS" : "MINT WINS")
                        : (leftWon ? "COMPUTER WINS" : "YOU WIN!");
        fittedText(canvas, who, menuW / 2f, menuH * 0.46f, typeU * 0.105f, menuW * 0.90f);

        // No final score line: the losing strip is empty and the winning one still
        // shows its remaining lives, right there at the edge of the screen.

        // The whole screen restarts the game, so the prompt is a button in spirit;
        // drawing it as one makes the affordance honest.
        String prompt = "PLAY AGAIN";
        text.setTextSize(typeU * 0.040f);
        float pw = text.measureText(prompt) + typeU * 0.13f;
        float ph = typeU * 0.115f;
        float px = menuW / 2f - pw / 2f;
        float py = menuH * 0.595f;
        float pulse = 0.5f + 0.5f * (float) Math.sin(System.currentTimeMillis() / 380.0);

        paint.setColor((colourOf(leftWon) & 0x00FFFFFF) | (((int) (0x20 + 0x1C * pulse)) << 24));
        canvas.drawRoundRect(px, py, px + pw, py + ph, ph / 2f, ph / 2f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3f * density);
        paint.setColor(colourOf(leftWon));
        canvas.drawRoundRect(px, py, px + pw, py + ph, ph / 2f, ph / 2f, paint);
        paint.setStyle(Paint.Style.FILL);

        text.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        text.setColor(PAPER);
        fittedText(canvas, prompt, menuW / 2f, py + ph * 0.63f, typeU * 0.040f, pw * 0.86f);

        canvas.restore();
    }
}
