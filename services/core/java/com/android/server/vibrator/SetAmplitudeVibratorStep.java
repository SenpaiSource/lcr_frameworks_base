/*
 * Copyright (C) 2022 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.server.vibrator;

import android.annotation.NonNull;
import android.os.SystemClock;
import android.os.Trace;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.vibrator.StepSegment;
import android.os.vibrator.VibrationEffectSegment;
import android.util.Slog;

import java.util.Arrays;
import java.util.List;

/**
 * Represents a step to turn the vibrator on and change its amplitude.
 *
 * <p>This step ignores vibration completion callbacks and control the vibrator on/off state
 * and amplitude to simulate waveforms represented by a sequence of {@link StepSegment}.
 */
final class SetAmplitudeVibratorStep extends AbstractComposedVibratorStep {
    /**
     * The repeating waveform keeps the vibrator ON all the time. Use a minimum duration to
     * prevent short patterns from turning the vibrator ON too frequently.
     */
    static final int REPEATING_EFFECT_ON_DURATION = 5000; // 5s

    SetAmplitudeVibratorStep(VibrationStepConductor conductor, long startTime,
            HalVibrator vibrator, VibrationEffect.Composed effect, int index,
            long pendingVibratorOffDeadline) {
        // This step has a fixed startTime coming from the timings of the waveform it's playing.
        super(conductor, startTime, vibrator, effect, index, pendingVibratorOffDeadline);
    }

    @NonNull
    @Override
    public List<Step> play() {
        // TODO: consider separating the "on" steps at the start into a separate Step.
        // TODO: consider instantiating the step with the required amplitude, rather than
        // needing to dig into the effect.
        Trace.traceBegin(Trace.TRACE_TAG_VIBRATOR, "SetAmplitudeVibratorStep");
        try {
            long now = SystemClock.uptimeMillis();
            long latency = now - startTime;
            if (VibrationThread.DEBUG) {
                Slog.d(VibrationThread.TAG,
                        "Running amplitude step with " + latency + "ms latency.");
            }

            if (mVibratorCompleteCallbackReceived && latency < 0) {
                // This step was run early because the vibrator turned off prematurely.
                // Turn it back on and return this same step to run at the exact right time.
                return turnVibratorBackOn(/* remainingDuration= */ -latency);
            }

            VibrationEffectSegment segment = effect.getSegments().get(segmentIndex);
            if (!(segment instanceof StepSegment stepSegment)) {
                Slog.w(VibrationThread.TAG,
                        "Ignoring wrong segment for a SetAmplitudeVibratorStep: " + segment);
                // Use original startTime to avoid propagating latencies to the waveform.
                return skipStep(startTime);
            }

            if (stepSegment.getDuration() == 0) {
                // Use original startTime to avoid propagating latencies to the waveform.
                return skipStep(startTime);
            }

            float amplitude = stepSegment.getAmplitude();
            if (amplitude > 0 && mPendingVibratorOffDeadline <= now
                    && stepSegment.getDuration() <= LiveTapWaveforms.MAX_SHORT_DURATION_MS
                    && LiveTapWaveforms.getInstance() != null
                    && (conductor.isShortLiveTapWaveform(effect)
                            || (effect.getRepeatIndex() < 0 && endsPulse()))) {
                VibrationAttributes attrs = getVibration().callerInfo.attrs;
                int usage = attrs.getUsage();
                float pulseAmplitude = amplitude;
                if (attrs.getUsageClass() == VibrationAttributes.USAGE_CLASS_FEEDBACK) {
                    int intensity = conductor.vibrationSettings.getCurrentIntensity(usage);
                    if (intensity == Vibrator.VIBRATION_INTENSITY_OFF) {
                        intensity = conductor.vibrationSettings.getDefaultIntensity(usage);
                    }
                    pulseAmplitude = LiveTapWaveforms.limitFeedbackAmplitude(amplitude, intensity);
                }
                conductor.nextVibratorCallbackStepId(getVibratorId());
                long duration = vibrator.onShortHaptic(
                        stepSegment.getDuration(), pulseAmplitude, usage);
                if (duration > 0) {
                    // LiveTap stops the waveform at its declared duration. Keep the next step
                    // on the vibration thread's timeline, without restarting a timed pulse.
                    mVibratorOnResult = duration;
                    mPendingVibratorOffDeadline = SystemClock.uptimeMillis() + duration;
                    getVibration().stats.reportVibratorOn(duration);
                    return nextSteps(mPendingVibratorOffDeadline, /* segmentsPlayed= */ 1);
                }
            }
            if (amplitude == 0) {
                if (mPendingVibratorOffDeadline > now) {
                    // Amplitude cannot be set to zero, so stop the vibrator.
                    stopVibrating();
                }
            } else {
                if (startTime >= mPendingVibratorOffDeadline) {
                    // Vibrator is OFF. Turn vibrator back on for the duration of another
                    // cycle before setting the amplitude.
                    long onDuration = getVibratorOnDuration(effect, segmentIndex);
                    if (onDuration > 0) {
                        long vibratorOnResult = startVibrating(onDuration, amplitude);
                        if (vibratorOnResult <= 0) {
                            // Error turning vibrator ON, cancel the waveform playback.
                            return cancelStep();
                        }
                    }
                } else {
                    changeAmplitude(amplitude);
                }
            }

            // Use original startTime to avoid propagating latencies to the waveform.
            long nextStartTime = startTime + segment.getDuration();
            return nextSteps(nextStartTime, /* segmentsPlayed= */ 1);
        } finally {
            Trace.traceEnd(Trace.TRACE_TAG_VIBRATOR);
        }
    }

    // Adjacent amplitude steps describe one continuous vibration. A silence separates pulses.
    private boolean endsPulse() {
        List<VibrationEffectSegment> segments = effect.getSegments();
        for (int i = segmentIndex + 1; i < segments.size(); i++) {
            if (!(segments.get(i) instanceof StepSegment next)) {
                return true;
            }
            if (next.getDuration() > 0) {
                return next.getAmplitude() == 0;
            }
        }
        return true;
    }

    private List<Step> turnVibratorBackOn(long remainingDuration) {
        long onDuration = getVibratorOnDuration(effect, segmentIndex);
        if (onDuration > 0) {
            onDuration += remainingDuration;
            if (VibrationThread.DEBUG) {
                Slog.d(VibrationThread.TAG,
                        "Turning the vibrator back ON using the remaining duration of "
                                + remainingDuration + "ms, for a total of " + onDuration + "ms");
            }

            float expectedAmplitude = vibrator.getCurrentAmplitude();
            long vibratorOnResult = startVibrating(onDuration, expectedAmplitude);
            if (vibratorOnResult <= 0) {
                // Error turning vibrator back ON, cancel the waveform playback.
                return cancelStep();
            }
        }
        // Return this same step to be played at the correct time.
        return Arrays.asList(new SetAmplitudeVibratorStep(conductor, startTime, vibrator,
                effect, segmentIndex, mPendingVibratorOffDeadline));
    }

    private long startVibrating(long duration, float amplitude) {
        if (VibrationThread.DEBUG) {
            Slog.d(VibrationThread.TAG,
                    "Turning on vibrator " + vibrator.getInfo().getId() + " for "
                            + duration + "ms");
        }
        int stepId = conductor.nextVibratorCallbackStepId(getVibratorId());
        long vibratorOnResult = vibrator.on(getVibration().id, stepId, duration);
        handleVibratorOnResult(vibratorOnResult);
        getVibration().stats.reportVibratorOn(vibratorOnResult);
        if (vibratorOnResult > 0) {
            changeAmplitude(amplitude);
        }
        return vibratorOnResult;
    }

    /**
     * Get the duration the vibrator will be on for a waveform, starting at {@code startIndex}
     * until the next time it's vibrating amplitude is zero or a different type of segment is
     * found.
     */
    private long getVibratorOnDuration(VibrationEffect.Composed effect, int startIndex) {
        List<VibrationEffectSegment> segments = effect.getSegments();
        int segmentCount = segments.size();
        int repeatIndex = effect.getRepeatIndex();
        int i = startIndex;
        long timing = 0;
        while (i < segmentCount) {
            VibrationEffectSegment segment = segments.get(i);
            if (!(segment instanceof StepSegment step)
                    // play() will ignore segments with zero duration, so it's important that
                    // zero-duration segments don't affect this method.
                    || (segment.getDuration() > 0 && step.getAmplitude() == 0)) {
                break;
            }
            timing += segment.getDuration();
            i++;
            if (i == segmentCount && repeatIndex >= 0) {
                i = repeatIndex;
                // prevent infinite loop
                repeatIndex = -1;
            }
            if (i == startIndex) {
                return Math.max(timing, REPEATING_EFFECT_ON_DURATION);
            }
        }
        if (i == segmentCount && effect.getRepeatIndex() < 0) {
            // Vibration ending at non-zero amplitude, add extra timings to ramp down after
            // vibration is complete.
            timing += conductor.vibrationSettings.getRampDownDuration();
        }
        return timing;
    }
}
