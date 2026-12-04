# Pong — portrait, one or two thumbs

A Pong for Android played the way a phone is actually held: upright, with a thumb on
the glass. One player against the computer, or two players sharing one phone — one half
of the screen each, sitting at opposite ends.

![Menu](docs/menu.png)
![Gameplay](docs/gameplay.png)
![CPU vs CPU](docs/demo.png)
![An item on the field](docs/items.png)
![Two balls after a split](docs/split.png)

**Install:** download `Pong-3.9.apk` from [Releases](../../releases) and open it on the
phone (allow "install unknown apps" for your browser or file manager when asked).
MinSdk 24 — Android 7.0 and later. No permissions, no network, no accounts.

## How it plays

- **1 PLAYER** — the computer takes the amber paddle on the left and you take the mint one
  on the right, so the phone can be held either way up without turning it round. Any
  touch moves your paddle; the computer plays at one of four levels chosen on the menu: **EASY**, **NORMAL**, **HARD**, **IMPOSSIBLE**.
  The ladder is not a speed dial — the computer always had twice the pace it needed.
  What changes is how much it knows and how late it commits: reaction time (250 → 0 ms),
  misjudgement of the intercept (±110 → 0 px), whether it reads spin, and how hard it
  tries. EASY and NORMAL have the same hands — both are slow, both misjudge the ball
  badly, both drift back to the middle between shots — and differ only in that NORMAL
  works out the spin once the ball is past the net, so a curveball stops being a free
  point. HARD is a different opponent: quicker, more accurate, and it reads spin the
  whole way. IMPOSSIBLE never errs. Every level plays the ball rather than merely
  returning it: it flies a set of candidate shots forward — contact point and swing
  direction are the only two things a paddle controls — and keeps the one that leaves you
  the most ground to cover beyond what your own speed allows. Aiming at the half of the
  court you have left is the crudest version of that idea; this is the whole search.
  There is no rubber-banding: a level is a consistent opponent.
- **2 PLAYERS** — the two of you sit at opposite ends of the phone. The half of the
  screen nearest you is yours: the near end takes the mint paddle, the far end the amber
  one, and the end screen says **YOU WIN!** turned to face whoever won.
- **CPU vs CPU** — the third mode on the menu hands both paddles to the computer and
  simply lets the match play. Nothing to touch: any tap returns to the menu, which the
  opening seconds say on screen. Both paddles play at the level selected on the menu, so
  the demo shows the difficulty ladder rather than a fixed exhibition, and it switches
  curveball on by itself — a showcase without spin is the boring case. It also plays for
  show: between two shots of similar merit it takes the hooked one, which a match would
  not do, because a curving ball follows a longer path and a longer path hands the
  opponent more time to cross. At **IMPOSSIBLE** that still adds up to a dead heat: the
  level never errs, the paddle reads the ball perfectly and moves 1% faster than it, so
  every shot comes back — measured, 102 returns in two minutes, every one of them bending
  at 1.8 rad/s, and no point. Pick HARD to watch a match that finishes (3-1 in a hundred
  seconds, a point roughly every twenty-three); IMPOSSIBLE is there to see what flawless
  looks like, and it looks like a rally that never ends.
- **Control** — touch anywhere in your half and your paddle jumps to your finger, then
  follows it. It is not steered towards your finger with any easing: the finger *is*
  the paddle, because lag is what makes a touch Pong feel broken.
- **A pointer keeps its half.** If your drag wanders over the centre line your paddle
  stays yours; the other player's thumb can never steal it.
- **Every contact carries a degree of noise.** A rally between two equal paddles is a
  deterministic system, and a deterministic system can settle into a cycle: the same two
  shots, the same two returns, no point — which is easiest to run into with two balls on
  the court. Each hit now leaves up to 1.2° off the pure geometry, which is about half a
  paddle's width over a full court: invisible as a change of play, enough that no two
  contacts are alike.
- **Rally** — where the ball lands along your paddle sets the angle (edge = steep,
  centre = flat) and every hit adds speed, so a long rally becomes a race.
- **The items are the answer to an unwinnable level.** Two IMPOSSIBLE paddles are exact
  and equal, so the rally between them never ended — 102 returns, no point. Items are the
  only thing in the game that breaks that symmetry: a frozen or poisoned paddle misses
  shots its plans say it should reach. Measured, IMPOSSIBLE now plays 3-1 in two and a
  half minutes. The computer also looks for items when it chooses a shot, because the
  effect lands on the other side of the court.
- **The computer plays the ball, not just returns it.** It stands a fraction of a paddle
  behind the contact point and waits, then swings through the ball at the last moment.
  That swing is the same swipe a hand makes, and it is the entire input to the spin: a
  paddle that arrives early and waits dead still returns a flat ball every time, which
  is what used to make the rallies look like a metronome.
- **The shot is chosen, not improvised.** Before it moves, the computer flies every
  candidate shot — nine contact points by three swings — forward with the ball's own
  physics: the same rotation, the same decay, the same guard that stops a curl from
  stalling. Each is scored by how far the far paddle has to travel beyond what its speed
  can cover in the flight time, so the winner is a shot into ground the opponent does not
  hold. A shot that would stall its own curve is planned as the straight ball it becomes,
  which is why the computer takes the ball near the middle when it wants a hook and near
  the edge when it wants an angle — the two cannot be had at once.
- **Items** — one is on the field at a time, at a random place and of a random kind, and
  they come often: roughly one every two to four seconds of rally.
  ball picks the effect up by passing over it, and the effect lands on the hand that
  touches the ball next — which is the other player, so an item is a weapon rather than a
  gift, and both paddles are trying to route the ball through it.
  **They arrive at random times, and the court rests in between**: after an item is taken
  or leaves, nothing appears for four to twelve seconds. An item nobody plays leaves after
  six seconds. Measured over a five-minute match: an item every 11 seconds, the court
  empty for nine seconds after each one, five or six items a minute. An item that is
  always there is scenery; one that shows up every so often is worth crossing the court
  for.
  - **Frozen** — the paddle wears ice for as long as it lasts: a blue overlay, so the
    reason it cannot keep up is on screen rather than in the player's head.
    The hand that touches the ball moves at 22% of its speed for 2.2
    seconds. It keeps its plans and loses its legs. Deliberately short and shallow: the
    effect can land on top of a split or a turbo, and a long helpless window on a
    two-ball rally is a lost point rather than a handicap.
  - **Poison** — the paddle wears a violet that flickers, the same idea one colour along,
    and the tint has to be strong: a half-transparent violet over mint reads as pale blue,
    which is the frozen colour it must not be mistaken for. The hand aims badly for four
    seconds — longer than freeze on purpose: freeze bites on the very next return, while
    a worse aim is a rate of error and needs the time to cost anything: the
    computer's misjudgement grows several times over, and a human's paddle shakes, which
    is what reduced accuracy means when the aim is a finger rather than a number.
  - **Turbo** — a shove, not a new top speed. The ball jumps to 135% of the rally pace
    and bleeds back to it with a time constant of 1.6 seconds; measured, the hits after a
    pickup read 1.27, 1.13, 1.08, 1.03, 1.02, 1.00. The paddles never speed up with it.
    A second turbo picked up while the first is still fading multiplies, to a 2.2 ceiling. That is what makes chasing two items in a row worth doing.
  - **Split** — the ball becomes two for the rest of the rally, thrown twelve degrees
    apart. Each is a ball in its own right: its own speed, spin, trail and carried
    effects. The point goes to whoever first lets *either* ball past them, so a split is
    a scramble rather than a duel. A paddle can only be in one place: the computer plays
    whichever ball reaches it first.
    Two things keep it from being a free point: the twin peels off three tenths of a
    second after the original, and it travels at 90% of the rally pace, so the pair never
    arrives together and the second arrival is a chase rather than a formality. A turbo is
    not inherited — the item sped up one ball, and a split does not double the gift.
    Measured on IMPOSSIBLE: splits that became a point within three seconds fell from 46%
    to 25%, and at full pace from a median of 1.0 s to 4.0 s.
- **Curveball (optional)** — a toggle on the menu before you start. On, the ball takes
  spin from how the paddle was travelling: swipe down as you hit and the ball bends
  down, swipe up and it bends up. Spin shows as two pips orbiting inside the ball, and
  it survives wall bounces, decaying slowly. The computer predicts curved paths with the
  same physics the ball uses, so it does not become a free win. The choice is remembered.
- **Sound** — five short synthesised tones: a bright *pock* when the ball meets a
  paddle (pitch and level rise with ball speed), a duller *tok* off the wall, a falling
  tone when a ball gets past a paddle (a fixed thud says something happened; a descending
  one says it got away), and a tick on each beat of the countdown.
- **Three beats before every exchange.** The ball waits at the centre and throws a ring
  off itself three times, once a second, with a tick on each beat — ring and tick are the
  same event. It gives a scrolling viewer a moment to look up and reads the serve as an
  event rather than a ball that appears.
  A shape that leaves the ball is also orientation-neutral. The count started as a
  numeral beside the ball, which had to be read: in portrait the court is turned a quarter
  turn, and the honest reading of that "3" is a sideways "ω".
- **Lives, not a scoreboard.** Each player has seven pips down the 1 cm strip at their
  edge, in their paddle colour. Every point the opponent wins turns one grey — the count
  is a shape you see at arm's length, never a number you have to read, and it sits in the
  band the thumb rests on instead of over the court. Lose all seven and the match is over;
  the winner is announced with a PLAY AGAIN button and the whole screen restarts.
- Leaving the app pauses the game; coming back shows PAUSED and a tap resumes the exact
  rally that was interrupted.

## Why it is built this way

- **One custom View, no layout XML.** A court is a rectangle, two bars and a circle.
  Canvas keeps the frame budget in one place and lets the court scale from the view's
  own height.
- **Swept paddle collision.** The ball is tested against the plane of the paddle between
  the previous and current position, so a ball at 1000 px/s cannot tunnel through a
  paddle on a dropped frame.
- **Frame-rate independent physics.** `dt` comes from Choreographer and is capped at
  50 ms so a stall cannot teleport the ball; speeds are in pixels per second.
- **The computer predicts, it does not cheat.** It aims at where the ball will cross its
  face, but its hand has a fixed top speed that does not rise with the rally: 21% of the
  top ball speed at EASY and NORMAL, 28% at HARD, 72% at IMPOSSIBLE. It follows a slow
  rally perfectly and can only catch a fast one from close by — which is what makes it
  beatable at the levels you can beat, and what makes it a wall at the one you cannot.
- **Paddle speed is a constant per level, not a fraction of the ball.** It used to be a
  multiple of whatever the ball was doing, which looks fair and is not: the paddle rose
  with every turbo, so the gap between hand and ball could never open and the turbo did
  nothing at all. Fixed, the ball's acceleration is the thing that finally beats the hand.
- **A rally heats up.** Past twelve seconds the ball starts gaining speed on top of the
  rally pace — 8% per second, up to double. Without it a rally between two equal paddles
  can run for three minutes: the ball is at its cap, the hand is fixed, and only an item
  can end it. The heat is the clock that every rally eventually runs out of.
- **Safe areas are respected.** Paddles sit inside the display cutout insets, so a
  notched phone does not clip them.
- **Portrait and immersive** by manifest and by request, screen kept awake, system bars
  hidden. Type sizes key off the short side of the screen, so the menu reads the same
  when the phone is turned.
- **The court is unchanged.** It is still the wide field with a paddle at each end and
  the ball crossing the short way; in portrait it is drawn turned a quarter turn, so it
  runs up the phone with a paddle at the top and one at the bottom. Only the menu and
  the overlays are laid out in screen coordinates.
- **The result faces its winner.** Two players sit at opposite ends of the phone, so
  the end screen is turned 180° to whichever end won. It says "YOU WIN!" because it is
  addressed to the person reading it, not to a scoreboard: the same screen is simply
  upside down to the player on the other end.

## Build

```bash
export JAVA_HOME=/usr/lib/jvm/openjdk-bin-21
export ANDROID_HOME=/home/carl/android-sdk
/home/carl/gradle-8.9/bin/gradle assembleRelease --no-daemon
# app/build/outputs/apk/release/app-release.apk
```

Debug builds also contain a frame-capture hook (`capture.req` in the app's external
files directory writes a PNG) because the test device never presents its framebuffer;
release builds compile it out.

## Structure

| Path | Role |
|---|---|
| `MainActivity.java` | window setup: portrait, immersive, keep-awake, pause/resume |
| `GameView.java` | simulation, touch handling and all drawing |

## Licence

MIT — see [LICENSE](LICENSE).
