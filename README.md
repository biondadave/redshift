# Redshift

An Android app that detects hand gestures with no camera and no radar — just the speaker and
the microphone the phone already has.

It plays a 20 kHz tone, which nobody in the room can hear, and listens to that same tone coming
back off your hand. A hand moving towards the phone reflects it back slightly high; a hand moving
away reflects it back slightly low. Read the size of that shift and you have the hand's speed;
read which side of the carrier it landed on and you have its direction. That is the whole idea,
and it is the same Doppler shift that makes an ambulance change pitch as it passes.

    Push a hand at it        play / pause
    Wave across it           next track
    Draw a hand back         previous track

Media control goes out as media key events, the same path the buttons on a pair of headphones
take, so it drives whatever is already playing without any special permission.

## Build

    ./gradlew assembleDebug
    ./gradlew installDebug

Needs a JDK 17 and an Android SDK; `local.properties` points at the latter. Everything else is
`androidx`. The FFT is written out in `dsp/Fft.kt` rather than pulled in — it is sixty lines, and
being able to read it is worth more here than being able to skip it.

## The numbers

The two-way shift is `2·v·f₀/c`. At 20 kHz that is **117 Hz for every metre per second**, so a hand
moving at a lazy 0.4 m/s lands 47 Hz off the carrier. Everything about the analysis follows from
wanting to resolve that:

| | | |
|---|---|---|
| Sample rate | 48 kHz | what the hardware runs at natively |
| Frame | 8192 samples | 171 ms, 5.86 Hz per bin |
| Hop | 2048 samples | 75% overlap, a reading every 43 ms |
| Window | Blackman-Harris | −92 dB sidelobes, 4-bin main lobe |
| Guard band | ±6 bins | ±35 Hz, blind below ~0.3 m/s |
| Read out to | ±96 bins | ±563 Hz, or 4.8 m/s |

The window is the load-bearing choice. The carrier leaking straight from the speaker into the
microphone sits 50-70 dB above the reflection being measured, so a window whose leakage skirt
falls off slowly would bury every gesture under the carrier's own spectral spread. Blackman-Harris
buys the sidelobe suppression and pays for it with a wide main lobe, which is what the guard band
is for.

## Why it does not fire at nothing

Three layers, and all three turned out to be necessary:

**Clutter subtraction.** Every bin is judged against its own recent minimum rather than against
zero, so the standing reflection off the table, the carrier's own smear and the reverberant tail
all cancel out and only what just changed survives. The background falls quickly and rises slowly,
so a passing hand cannot teach itself into it.

**Peak against median, not total power.** A hand piles its energy into a handful of bins at one
velocity; noise spreads itself evenly across the band and lifts the median as much as the peak.
Comparing the strongest bin to the median of the band is a constant-false-alarm detector that
adapts to whatever the room is doing for free. Summing the band's power instead — the obvious
thing, and the first thing this did — fires several times a minute on an empty room.

**A burst, not a frame.** Frames overlap by 75%, so a single click — a door, a keyboard, a knock
on the table — lands in exactly four consecutive frames and can look like motion in every one of
them. A gesture has to hold for five, which makes an impulse structurally unable to pass rather
than merely unlikely to.

Measured on a moto g86 sitting undisturbed on a desk, the detection statistic runs a mean of
10.5 dB with a 1.4 dB deviation and never broke 16.3 dB across a minute of frames — close to the
`ln(bins)/ln(2)` the theory gives for 182 bins of noise. The trigger sits at 19.5 dB. A hand at
arm's length arrives around 15 dB above that.

## Reading the display

The spectrum is the moving part of the room, not the raw signal: at rest it is nearly empty, and a
hand puts a bump on one side of it. Blue to the right of the carrier is approaching, red to the
left is receding — which is where the name comes from. Distance from the centre is speed; the axis
is labelled in both hertz and metres per second.

`signal` is the peak-over-median statistic in dB, the number the trigger is compared against.
Watch it while you move and you will know immediately whether a gesture is going to register.

## Tuning

**Sensitivity** shifts every threshold together. Right in a quiet room, left if it is firing at
nothing. Everything it moves lives in `GestureRecognizer.Companion`, and every constant there says
what it is for.

**Carrier** moves the tone. Higher is more inaudible and more directional; lower survives a
speaker that rolls off early. Anything on a 10 Hz boundary loops seamlessly. If a dog objects, or
if you can hear a faint whine, move it — some people hear 17 kHz well into their thirties, and
almost nobody hears 20.

## What it cannot do

**No left or right.** One speaker and one microphone give radial speed and nothing else. Towards,
away, and back-and-forth is the whole vocabulary; getting a direction across the phone would need
a second microphone and phase, which is a different app.

**Nothing slower than about 0.3 m/s**, which is the guard band. A hand creeping in reads as
nothing at all.

**The capture path matters.** UNPROCESSED is used where the phone offers it, VOICE_RECOGNITION
otherwise, and every voice effect on the session is explicitly disabled — acoustic echo
cancellation exists to remove the speaker's output from the microphone signal, which is to say it
exists to delete exactly what this is trying to measure. A device that force-feeds a speech-tuned
capture path may roll 20 kHz off so hard that nothing comes back; the header says `no tone` when
that happens.

**It needs the media volume up.** The tone plays as media, because the tidier-looking choice —
sonification — routes to the system stream, and a phone with system sounds off then emits nothing
at all while reporting success at every layer. Nothing gets ducked by this: ducking follows an
audio focus request, and this app never makes one.
