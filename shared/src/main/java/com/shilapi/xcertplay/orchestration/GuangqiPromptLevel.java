// SPDX-License-Identifier: AGPL-3.0-only
package com.shilapi.xcertplay.orchestration;

import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * The car's main volume, raised while DiPlay's guidance plays, inside system_server
 * ({@code docs/SELF_MIX_PLAN.md} D4). DiPlay calls it over Binder and lowers everything else it plays
 * by the same number of dB, so only the prompt gets louder; the car stays in its media mode.
 *
 * <p>The raise goes through {@code DspService.setVolume_native(0, step, 0)}, the call the car makes
 * for its own navigation mode (step 20). {@code setVolumeByFlag}, which the volume keys use, would
 * save the raised level as the driver's media volume at once and clear a media mute. This call does
 * neither and shows no bar: {@code mPolicyVolumes} keeps the driver's level, which is what everything
 * goes back to.
 *
 * <p>With the car's media muted a prompt is still heard, as in the car's navigation mode: DiPlay
 * silences its own music, and the muted channel is opened for the prompt only. {@code isMediaMute}
 * stays on and nobody is told, so the mute icon and DiPlay's own hint do not move.
 *
 * <p>Nothing here outlives a prompt. Level and mute go back when DiPlay releases them, when its
 * process dies, when it gives no sign of life for {@link Hold#EXPIRY_MILLIS}, and as soon as the car
 * leaves media mode or reverses. A call into the car that fails ends the hold as well, and what could
 * not be put back is tried again. Like {@link GuangqiVolumeHook} this is Java in the main dex, and
 * nothing it throws may reach system_server.
 */
public final class GuangqiPromptLevel extends Binder {
    public static final String DESCRIPTOR = "com.shihab.diplay.PromptLevel";
    /** token, level, delay ms, step ms → why not ("" when held), the driver's own level, 1 when muted. */
    public static final int CALL_HOLD = IBinder.FIRST_CALL_TRANSACTION;
    /** token → 1 while still held. */
    public static final int CALL_RENEW = IBinder.FIRST_CALL_TRANSACTION + 1;
    /** token, delay ms. */
    public static final int CALL_RELEASE = IBinder.FIRST_CALL_TRANSACTION + 2;
    /** To the holder's token: the level is back at the driver's own, and why. */
    public static final int TELL_LOST = IBinder.FIRST_CALL_TRANSACTION;
    /** To the holder's token: a volume key set this navigation level. */
    public static final int TELL_NAVIGATION = IBinder.FIRST_CALL_TRANSACTION + 1;
    /** To the holder's token: the driver muted (1) or unmuted (0) the car's media during the prompt. */
    public static final int TELL_MUTE = IBinder.FIRST_CALL_TRANSACTION + 2;

    private static final String TAG = "DiPlayPromptLevel";

    /** What the hold needs of the car. Read again at every step, never remembered. */
    interface Car {
        /** Why the level must be left alone now, null when it may be raised. */
        String refusal() throws Exception;

        /** The step the car plays media at by itself: the driver's level, with speed compensation. */
        int ownLevel() throws Exception;

        /** Sets the main volume; false, with nothing done, when {@link #refusal} no longer is null. */
        boolean set(int level) throws Exception;

        /** Sets the driver's own level again, unless the car has moved on to a source with its own. */
        void putBack(int ownLevel) throws Exception;

        /** True while the driver has the car's media muted: its channel is closed, its music stream at 0. */
        boolean muted() throws Exception;

        /** Opens the muted channel and the music stream; false when {@link #refusal} no longer is null. */
        boolean open() throws Exception;

        /** Closes again what {@link #open} opened, unless the driver has unmuted since. */
        void close() throws Exception;
    }

    private final Hold hold;
    private final Handler worker;
    private final Runnable step = new Runnable() {
        @Override
        public void run() {
            step();
        }
    };
    // Guarded by hold.
    private IBinder token;
    private DeathRecipient death;

    GuangqiPromptLevel(Car car, Handler worker) {
        this.hold = new Hold(car);
        this.worker = worker;
    }

    /**
     * True while a prompt holds the level: volume keys then set the navigation level. Asked on the
     * car's policy thread, so without the lock: a step may be waiting for the DSP to finish a fade.
     */
    boolean held() {
        return hold.held();
    }

    /** A volume key set the navigation level during a prompt: DiPlay works the loudness out again. */
    void navigationChanged(int level) {
        IBinder to;
        synchronized (hold) {
            to = hold.held() ? token : null;
        }
        tell(to, TELL_NAVIGATION, "", level);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code != CALL_HOLD && code != CALL_RENEW && code != CALL_RELEASE) {
            return super.onTransact(code, data, reply, flags);
        }
        // DiPlay shares the system uid; nobody else may move the car's volume.
        if (Binder.getCallingUid() != Process.myUid()) return false;
        data.enforceInterface(DESCRIPTOR);
        try {
            IBinder from = data.readStrongBinder();
            if (code == CALL_HOLD) {
                int level = data.readInt();
                long delay = data.readLong();
                long stepMillis = data.readLong();
                String refusal;
                int own;
                boolean muted;
                synchronized (hold) {
                    refusal = hold.hold(level, delay, stepMillis, now());
                    own = hold.ownLevel();
                    muted = hold.muted();
                    if (refusal == null) follow(from);
                }
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeString(refusal == null ? "" : refusal);
                    reply.writeInt(own);
                    reply.writeInt(muted ? 1 : 0);
                }
            } else if (code == CALL_RENEW) {
                boolean held;
                synchronized (hold) {
                    held = from == token && hold.renew(now());
                }
                if (reply != null) {
                    reply.writeNoException();
                    reply.writeInt(held ? 1 : 0);
                }
                // The step below also starts the watch again, should it ever have stopped.
            } else {
                long delay = data.readLong();
                synchronized (hold) {
                    if (from == token) {
                        hold.release(delay, now());
                        follow(null);
                    }
                }
                if (reply != null) reply.writeNoException();
            }
        } catch (Throwable error) {
            Log.w(TAG, "call " + code + " failed", error);
            if (code == CALL_HOLD && reply != null) {
                reply.setDataPosition(0);
                reply.writeNoException();
                reply.writeString("call failed: " + error);
                reply.writeInt(0);
                reply.writeInt(0);
            }
        }
        worker.removeCallbacks(step);
        worker.post(step);
        return true;
    }

    /** Watches the holder's process, so its death puts the level back at once. Under {@link #hold}. */
    private void follow(final IBinder next) {
        if (next == token) return;
        if (token != null && death != null) {
            try {
                token.unlinkToDeath(death, 0);
            } catch (Throwable ignored) {
            }
        }
        token = next;
        death = null;
        if (next == null) return;
        DeathRecipient recipient = new DeathRecipient() {
            @Override
            public void binderDied() {
                worker.post(new Runnable() {
                    @Override
                    public void run() {
                        died(next);
                    }
                });
            }
        };
        try {
            next.linkToDeath(recipient, 0);
            death = recipient;
        } catch (Throwable gone) {
            recipient.binderDied();
        }
    }

    private void died(IBinder who) {
        try {
            synchronized (hold) {
                if (who != token) return;
                token = null;
                death = null;
                hold.drop("DiPlay died", now());
                hold.takeLost();
            }
            Log.i(TAG, "DiPlay died during a prompt; the car's level goes back");
        } catch (Throwable error) {
            Log.w(TAG, "could not end the hold", error);
        }
        // Tries again what could not be put back.
        step();
    }

    private void step() {
        IBinder holder = null;
        String lost = null;
        Boolean muted = null;
        Throwable failure = null;
        // Whatever happens here, the watch goes on until the hold says that nothing is left to do.
        long next = Hold.WATCH_MILLIS;
        try {
            synchronized (hold) {
                next = hold.step(now());
                failure = hold.takeFailure();
                holder = token;
                muted = hold.takeMuteChange();
                lost = hold.takeLost();
                if (lost != null) follow(null);
            }
        } catch (Throwable error) {
            Log.w(TAG, "step failed", error);
        }
        if (failure != null) {
            Log.w(TAG, next >= 0 ? "a call into the car failed; trying again in " + next + " ms"
                : "a call into the car failed", failure);
        }
        if (lost != null) tell(holder, TELL_LOST, lost, 0);
        else if (muted != null) tell(holder, TELL_MUTE, "", muted ? 1 : 0);
        if (next >= 0) {
            worker.removeCallbacks(step);
            worker.postDelayed(step, next);
        }
    }

    private static void tell(IBinder to, int code, String reason, int level) {
        if (to == null) return;
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(reason);
            data.writeInt(level);
            to.transact(code, data, null, IBinder.FLAG_ONEWAY);
        } catch (Throwable error) {
            Log.w(TAG, "could not tell DiPlay", error);
        } finally {
            data.recycle();
        }
    }

    private static long now() {
        return android.os.SystemClock.uptimeMillis();
    }

    /**
     * Where the level is and where it goes: one DSP step at a time, so DiPlay's own steps the other
     * way stay in time with it. Only fields and the {@link Car}; the caller brings the time and the lock.
     */
    static final class Hold {
        /** The step the car's own navigation mode plays at; a prompt is never raised above it. */
        static final int HIGHEST = 20;
        /** Without a renewal for this long the level goes back. */
        static final long EXPIRY_MILLIS = 5_000L;
        /** How often the car is looked at while the level stands still. */
        static final long WATCH_MILLIS = 200L;
        /** Putting back what a failed call left: tries, and the first wait between them, which doubles. */
        static final int TRIES = 8;
        static final long RETRY_MILLIS = 50L;
        private static final long LONGEST_RETRY_MILLIS = 2_000L;
        /** A target that means the driver's own level, whatever it is by then. */
        private static final int OWN = -1;

        private final Car car;
        private volatile boolean held;
        /** False when the car's level is its own and nothing is under way. */
        private boolean active;
        private int own;
        private int level;
        private int target = OWN;
        private long stepMillis = 20L;
        private long nextStepAt;
        private long expiresAt;
        private String lost;
        /** Targets still waiting for their time, {at, target}, earliest first. */
        private final ArrayDeque<long[]> later = new ArrayDeque<long[]>();

        /** The driver's media mute as last seen, and whether the prompt has its channel open. */
        private boolean muted;
        private boolean opened;
        private boolean muteChanged;
        /** DiPlay's music must be silent before the channel opens: not before this, which is this long. */
        private long openAt;
        private long openDelay;

        /**
         * The car may not be at its own level, or its muted channel may be open. Set before the call
         * that does it, since a call that fails may still have been carried out, and cleared only once
         * the car is known to be back.
         */
        private boolean owesLevel;
        private boolean owesClose;
        private int tries;
        private long retryAt;
        private Throwable failure;

        Hold(Car car) {
            this.car = car;
        }

        boolean held() {
            return held;
        }

        int ownLevel() {
            return own;
        }

        boolean muted() {
            return muted;
        }

        /** Why the last hold ended without a release, once. */
        String takeLost() {
            String reason = lost;
            lost = null;
            return reason;
        }

        /** The last call into the car that failed, once. */
        Throwable takeFailure() {
            Throwable error = failure;
            failure = null;
            return error;
        }

        /** The new state when the driver muted or unmuted during the hold, once; null otherwise. */
        Boolean takeMuteChange() {
            if (!muteChanged) return null;
            muteChanged = false;
            return held ? muted : null;
        }

        /**
         * Goes to {@code wanted} from {@code now + delay} on, never below the driver's own level.
         * Returns why not, or null.
         */
        String hold(int wanted, long delay, long stepMillis, long now) {
            try {
                return take(wanted, delay, stepMillis, now);
            } catch (Throwable error) {
                return fail(error, now);
            }
        }

        private String take(int wanted, long delay, long stepMillis, long now) throws Exception {
            String refusal = car.refusal();
            if (refusal != null) {
                if (held) drop(refusal, now);
                return refusal;
            }
            if (!active) {
                if (owesLevel || owesClose) {
                    // Still not back from the last prompt: that first, and no raise on top of it.
                    tries = 0;
                    retryAt = now;
                    if (putBack(now) >= 0) return "the car's level could not be put back";
                }
                own = car.ownLevel();
                level = own;
                target = OWN;
                nextStepAt = now;
                muted = car.muted();
                opened = false;
                active = true;
            }
            long start = now + Math.max(0L, delay);
            if (!held && !opened) {
                openDelay = Math.max(0L, delay);
                openAt = start;
            }
            held = true;
            this.stepMillis = Math.max(5L, Math.min(100L, stepMillis));
            expiresAt = now + EXPIRY_MILLIS;
            from(start, Math.max(0, Math.min(HIGHEST, wanted)));
            return null;
        }

        boolean renew(long now) {
            if (held) expiresAt = now + EXPIRY_MILLIS;
            return held;
        }

        void release(long delay, long now) {
            if (!held) return;
            held = false;
            from(now + Math.max(0L, delay), OWN);
        }

        /** Ends the hold; the mute and the driver's own level are back at once, or as soon as the car lets them. */
        void drop(String reason, long now) {
            if (held) lost = reason;
            held = false;
            active = false;
            opened = false;
            muteChanged = false;
            later.clear();
            target = OWN;
            level = own;
            tries = 0;
            retryAt = now;
            putBack(now);
        }

        /** A call into the car failed: the hold is over. Returns the reason. */
        private String fail(Throwable error, long now) {
            failure = error;
            String reason = "car call failed: " + error;
            drop(reason, now);
            return reason;
        }

        /**
         * Puts back what is owed when it is time to; returns when to come again in ms, -1 when nothing
         * is owed or it was tried {@link #TRIES} times. What is owed even then waits for the next prompt.
         */
        private long putBack(long now) {
            if (!owesLevel && !owesClose || tries >= TRIES) return -1;
            if (now < retryAt) return retryAt - now;
            tries++;
            // Each on its own: one that fails must not keep the other from going back.
            if (owesClose) {
                try {
                    car.close();
                    owesClose = false;
                } catch (Throwable error) {
                    failure = error;
                }
            }
            if (owesLevel) {
                try {
                    // The driver may have moved it since.
                    own = car.ownLevel();
                } catch (Throwable error) {
                    failure = error;
                }
                try {
                    car.putBack(own);
                    owesLevel = false;
                } catch (Throwable error) {
                    failure = error;
                }
            }
            if (!owesLevel && !owesClose || tries >= TRIES) return -1;
            retryAt = now + Math.min(LONGEST_RETRY_MILLIS, RETRY_MILLIS << (tries - 1));
            return retryAt - now;
        }

        /** Sets the main volume; false, with nothing done, when the car no longer lets it. */
        private boolean move(int to) throws Exception {
            boolean before = owesLevel;
            owesLevel = true;
            if (!car.set(to)) {
                owesLevel = before;
                return false;
            }
            level = to;
            owesLevel = to != own;
            return true;
        }

        /** The newest target wins from its time on; older ones that would come after it are dropped. */
        private void from(long at, int goal) {
            for (Iterator<long[]> i = later.iterator(); i.hasNext(); ) {
                if (i.next()[0] >= at) i.remove();
            }
            later.addLast(new long[] {at, goal});
        }

        /** Does what is due; returns when to come again in ms, or -1 when nothing is left to do. */
        long step(long now) {
            if (active) {
                try {
                    long next = advance(now);
                    if (active) return next;
                } catch (Throwable error) {
                    fail(error, now);
                }
            }
            return putBack(now);
        }

        private long advance(long now) throws Exception {
            int carLevel = car.ownLevel();
            // The car has just set a level of its own: the driver's slider, the speed, or an unmute.
            boolean rewritten = carLevel != own;
            own = carLevel;
            String refusal = car.refusal();
            if (refusal == null && held && now >= expiresAt) refusal = "no sign of life from DiPlay";
            if (refusal != null) {
                // Whoever holds it is told; a release that was still on its way down is just finished.
                drop(refusal, now);
                return -1;
            }
            if (car.muted() != muted) {
                // The driver's own press has just closed or opened the channel for good.
                muted = !muted;
                opened = false;
                owesClose = false;
                muteChanged = true;
                if (muted) openAt = now + openDelay; else rewritten = true;
            }
            if (rewritten) {
                level = held ? Math.max(level, own) : own;
                if (level == own) owesLevel = false; else if (!move(level)) return 0;
            }
            while (!later.isEmpty() && later.peekFirst()[0] <= now) target = (int) later.pollFirst()[1];
            if (target == OWN && opened) {
                car.close();
                opened = false;
                owesClose = false;
            }
            int goal = target == OWN ? own : Math.max(target, own);
            boolean silent = muted && !opened;
            if (level != goal && (silent || now >= nextStepAt)) {
                // Nobody hears a closed channel move, so it goes there in one.
                int next = silent ? goal : level + (goal > level ? 1 : -1);
                if (!move(next)) return 0;
                nextStepAt = now + stepMillis;
            }
            if (silent && held && target != OWN && now >= openAt) {
                owesClose = true;
                if (!car.open()) {
                    owesClose = false;
                    return 0;
                }
                opened = true;
            }
            if (level != goal) return Math.max(1L, nextStepAt - now);
            if (later.isEmpty() && !held) {
                active = false;
                return -1;
            }
            long wait = WATCH_MILLIS;
            if (!later.isEmpty()) wait = Math.min(wait, later.peekFirst()[0] - now);
            if (held && muted && !opened) wait = Math.min(wait, openAt - now);
            return Math.max(1L, wait);
        }
    }
}
