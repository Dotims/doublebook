import { FIGURES, inWhite } from "./Cast.ts";
import { Floor, type Lamp } from "./Floor.ts";
import { type Box, type Formation, formation, lettering, random, type Spot } from "./formation.ts";
import { assign, crescent, newcomer, queue, turned, type Walker, walk } from "./walk.ts";

/** What one person does in a race, in ms since its start. */
export interface Errand {
  start: number;
  /** The sale has read the request. */
  core: number;
  lineTo: number;
  /** The sale has decided. */
  done: number;
  outcome: "won" | "waited" | "late" | "failed";
}

/** Where everything is on the canvas. */
export interface Room {
  width: number;
  height: number;
  /** Nobody stands above or below. */
  top: number;
  bottom: number;
  letters: Box;
  /** The light around the chair. */
  lamp: Lamp;
}

const REPAINT_MS = 420;
/** The people wait until the slider rests. */
const FOLLOW_MS = 120;
/** People go on looking around for so long after the pointer has moved. */
const LIVELY_MS = 5000;
/** Speeds, in halves of the shoulders a second. */
const PACE = { stroll: 34, back: 32, run: 46, sprint: 76 };
/** The one in the chair is the most important person in the house. */
const WINNER = 1.6;

interface Job {
  who: Walker;
  errand: Errand;
  home: Spot;
  outside: Spot;
  inside: Spot;
  at: "home" | "outside" | "inside" | "away";
  /** Seconds since this person came inside. */
  stayed: number;
}

interface Race {
  jobs: Job[];
  now: number;
  /** Ms of the race in one second of the replay. */
  speed: number;
}

/** The floor of the theatre: letters, people on them, and one chair that all of them want. */
export class Crowd extends Floor {
  private room: Room | null = null;
  private walkers: Walker[] = [];
  private lines: string[] = [];
  private people = 0;
  private size = 0;
  private wanted = 0;
  private paintNow = { path: new Path2D(), before: new Path2D(), since: Number.NEGATIVE_INFINITY };
  /** When people go to their places in the letters, or null if they have gone. */
  private follow: number | null = null;
  private eager = false;
  private race: Race | null = null;
  /** What the floor says when the race is over, and the places on it. Null until that is known. */
  private ending: { lines: string[]; places: Formation } | null = null;
  /** Those that nobody has taken yet, as soon as the new words are on the floor. */
  private free: Spot[] | null = null;
  private seated: Walker | null = null;
  private pointer: Spot | null = null;
  private lively = 0;
  private seconds = 0;
  private readonly rand = random(1912);

  /** Nobody walks because the window has another size. */
  layout(room: Room) {
    const first = this.room === null;
    this.room = room;
    this.fit(room.width, room.height);
    if (this.lines.length === 0) return;
    this.write(this.lines);
    this.paintNow.since = Number.NEGATIVE_INFINITY;
    if (first) {
      this.follow = 0;
      if (this.calm) this.populate();
    } else {
      this.race = null;
      const people = this.walkers.filter((who) => who !== this.seated);
      const { spots, size } = this.places(this.lines, people.length);
      this.wanted = size;
      people.forEach((who, i) => {
        who.goal = spots[i];
      });
      this.arrive();
    }
    this.draw();
    this.wake();
  }

  /** Writes on the floor. The people follow a moment later. */
  stand(lines: string[], people: number, eager = false) {
    [this.lines, this.people, this.eager] = [lines, people, eager];
    [this.race, this.ending, this.free] = [null, null, null];
    if (!this.room) return;
    this.write(lines);
    this.follow = performance.now() + FOLLOW_MS;
    if (this.calm) this.populate();
    this.wake();
  }

  /** Everybody runs for the chair. The errands come in the order in which they were served. */
  begin(errands: Errand[], speed: number) {
    if (!this.room) return;
    if (this.follow !== null) this.populate();
    const { letters, lamp, width } = this.room;
    const size = this.wanted;
    const to = Math.atan2(
      letters.y + letters.height / 2 - lamp.y,
      letters.x + letters.width / 2 - lamp.x,
    );
    const far = (who: Walker) => Math.hypot(who.goal.x - lamp.x, who.goal.y - lamp.y);
    const people = this.walkers
      .filter((who) => !this.leaves(who))
      .map((who) => ({ who, far: far(who) + this.rand() * size * 14 }))
      .sort((a, b) => a.far - b.far);
    const inOrder = errands.toSorted((a, b) => a.core - b.core).slice(0, people.length);
    // Everybody in the house can see who is in white.
    const winner = inOrder.findIndex(({ outcome }) => outcome === "won");
    const white = people.findIndex(({ who }) => inWhite(who.figure));
    if (winner >= 0 && white >= 0) {
      [people[winner], people[white]] = [people[white], people[winner]];
    }
    const line = errands.filter(({ outcome }) => outcome === "won" || outcome === "waited");
    const inLine = queue(line.length, lamp, this.chair().size * 1.15 + size * 1.7, size, to);
    const { top, bottom } = this.room;
    const free = ({ x, y }: Spot) =>
      y > top + size && y < bottom - size && x > size && x < width - size;
    // On a small screen a large crowd has to stand closer.
    const outside =
      [1, 0.85, 0.7, 0.55]
        .map((closer) => crescent(errands.length, lamp, lamp.radius, size * closer, to, free))
        .find((spots) => spots.length === errands.length) ?? [];
    const jobs = inOrder.map((errand, i): Job => {
      const { angle, ...spot } = outside[i % outside.length];
      const reach = lamp.radius - size * 2.6;
      const look = { x: lamp.x + Math.cos(angle) * reach, y: lamp.y + Math.sin(angle) * reach };
      const { who } = people[i];
      return {
        who,
        errand,
        home: who.goal,
        outside: spot,
        inside: inLine[line.indexOf(errand)] ?? look,
        at: "home",
        stayed: 0,
      };
    });
    this.race = { jobs, now: 0, speed };
    this.wake();
  }

  /** The moment of the race to show. */
  clock(now: number) {
    if (!this.race) return;
    this.race.now = now;
    this.wake();
  }

  /** What is written on the floor when the chair is taken. */
  end(lines: string[]) {
    if (!this.race || !this.room) return;
    const losers = this.race.jobs.filter(({ errand }) => errand.outcome !== "won").length;
    this.ending = { lines, places: this.places(lines, losers) };
    if (this.calm) this.finish(this.race);
    this.wake();
  }

  point(at: Spot | null) {
    if (this.calm) return;
    this.pointer = at;
    this.lively = performance.now() + LIVELY_MS;
    this.wake();
  }

  private write(lines: string[]) {
    const { letters } = this.room as Room;
    const { path } = this.paintNow;
    this.lines = lines;
    this.paintNow = {
      path: new Path2D(lettering(lines, letters).paint),
      before: path,
      since: performance.now(),
    };
  }

  private places(lines: string[], people: number): Formation {
    const { letters, width } = this.room as Room;
    const largest = Math.min(17, Math.max(8, width * 0.0105));
    return formation(lettering(lines, letters), people, largest);
  }

  /** Everybody goes to a place in the letters. Newcomers come in, the others leave. */
  private populate() {
    this.follow = null;
    if (this.seated) this.seated.seated = false;
    this.seated = null;
    const { spots, size } = this.places(this.lines, this.people);
    this.wanted = size;
    if (this.walkers.length === 0) this.size = this.wanted;
    const { without, open } = assign(this.walkers, shuffled(spots, this.rand));
    for (const who of this.walkers) who.pace = PACE.stroll + 16 * this.rand();
    for (const who of without) {
      who.goal = this.door(who.y);
      who.pace = 52;
    }
    for (const spot of open) {
      const who = newcomer(this.door(spot.y), spot, Math.floor(this.rand() * FIGURES));
      who.pace = 46 + 30 * this.rand();
      who.gait = this.rand() * 6;
      this.walkers.push(who);
    }
    const { lamp } = this.room as Room;
    for (const who of this.walkers) {
      who.rest = this.eager ? Math.atan2(lamp.y - who.goal.y, lamp.x - who.goal.x) : 0;
    }
    if (this.calm) this.arrive();
  }

  /** A place outside of the picture, on the side of the letters. */
  private door(y: number): Spot {
    const { width } = this.room as Room;
    return { x: -this.wanted * 4 - this.rand() * width * 0.3, y: y + (this.rand() - 0.5) * 80 };
  }

  private readonly leaves = (who: Walker) => who.goal.x < 0;

  /** Without motion everybody is there at once. */
  private arrive() {
    this.walkers = this.walkers.filter((who) => !this.leaves(who));
    for (const who of this.walkers) {
      Object.assign(who, { ...who.goal, vx: 0, vy: 0, stride: 0, face: who.rest, head: who.rest });
    }
    this.size = this.wanted;
    if (this.seated) {
      this.sit(this.seated);
      this.seated.scale = WINNER;
    }
  }

  /** The end of a race for those who want no motion. */
  private finish(race: Race) {
    for (const job of race.jobs) {
      if (job.errand.outcome === "won") this.sit(job.who);
      else this.sendAway(job);
    }
    this.race = null;
    this.arrive();
    this.paintNow.since = Number.NEGATIVE_INFINITY;
  }

  /** The chair looks at the letters. */
  private chair() {
    const { letters, lamp } = this.room as Room;
    return {
      size: Math.max(this.size * 2.2, lamp.radius * 0.17),
      angle: letters.x + letters.width < lamp.x ? Math.PI : -Math.PI / 2,
    };
  }

  private sit(who: Walker) {
    const { lamp } = this.room as Room;
    const { size, angle } = this.chair();
    const back = size * 0.1;
    const spot = { x: lamp.x - Math.cos(angle) * back, y: lamp.y - Math.sin(angle) * back };
    Object.assign(who, { ...spot, goal: spot, vx: 0, vy: 0, stride: 0, rest: angle, seated: true });
    if (this.seated !== who) who.face = angle + turned(angle, who.face) * 0.4;
    this.seated = who;
  }

  /** To a free place in the last words, or home while nobody knows yet what they are. */
  private sendAway(job: Job) {
    if (this.ending && !this.free) {
      const { lines, places } = this.ending;
      this.write(lines);
      this.wanted = places.size;
      this.free = places.spots.toSorted((a, b) => a.x - b.x);
    }
    job.at = "away";
    job.who.goal = this.free?.shift() ?? job.home;
    job.who.rest = 0;
    job.who.pace = PACE.back + 14 * this.rand();
  }

  private direct(race: Race, seconds: number) {
    const { lamp } = this.room as Room;
    const { now, speed } = race;
    const paceTo = (who: Walker, goal: Spot, until: number) => {
      const left = Math.max(0.12, (until - now) / speed);
      const far = Math.hypot(goal.x - who.x, goal.y - who.y) / this.size;
      return Math.min(PACE.sprint, Math.max(PACE.run, (far / left) * 1.15));
    };
    for (const job of race.jobs) {
      const { who, errand } = job;
      if (job.at === "away") continue;
      who.rest = Math.atan2(lamp.y - who.y, lamp.x - who.x);
      if (job.at === "home" && now >= errand.start) {
        job.at = "outside";
        who.goal = job.outside;
        who.pace = paceTo(who, job.outside, errand.core);
      }
      if (job.at === "outside" && now >= errand.core) {
        job.at = "inside";
        who.goal = job.inside;
        who.pace = paceTo(who, job.inside, errand.done);
      }
      if (job.at !== "inside") continue;
      job.stayed += seconds;
      if (errand.outcome === "won") {
        if (now < errand.lineTo) continue;
        who.goal = lamp;
        who.pace = paceTo(who, lamp, errand.done);
        if (Math.hypot(lamp.x - who.x, lamp.y - who.y) < this.chair().size) {
          job.at = "away";
          this.sit(who);
        }
      } else if (now >= errand.done) {
        const there = Math.hypot(job.inside.x - who.x, job.inside.y - who.y) < this.size * 1.5;
        if (there || job.stayed > 0.7) this.sendAway(job);
      }
    }
    // The words can come later than the first people who went away.
    if (this.ending && !this.free) {
      for (const job of race.jobs) {
        if (job.at === "away" && !job.who.seated) this.sendAway(job);
      }
    }
  }

  protected step(seconds: number, time: number): boolean {
    this.seconds += seconds;
    if (this.follow !== null && time >= this.follow) this.populate();
    if (this.race) this.direct(this.race, seconds);
    const walking = walk(this.walkers, seconds, this.size);
    this.walkers = this.walkers.filter((who) => !this.leaves(who) || who.x > -this.size * 3);
    const growing = Math.abs(this.wanted - this.size) > 0.02;
    this.size += (this.wanted - this.size) * (growing ? 1 - Math.exp(-seconds * 6) : 1);
    const rising = this.stretch(seconds);
    const looking = this.lookAround(seconds, time < this.lively);
    const painting = time - this.paintNow.since < REPAINT_MS;
    const racing = this.race?.jobs.some(({ at }) => at !== "away") ?? false;
    const moving = walking || growing || rising || looking;
    return moving || painting || racing || this.follow !== null;
  }

  /** The winner grows into the chair, and gets up as one of many. */
  private stretch(seconds: number): boolean {
    const quick = this.calm ? 1 : 1 - Math.exp(-seconds * 5);
    let changing = false;
    for (const who of this.walkers) {
      const missing = (who.seated ? WINNER : 1) - who.scale;
      if (missing === 0) continue;
      who.scale = Math.abs(missing) < 0.005 ? who.scale + missing : who.scale + missing * quick;
      changing = true;
    }
    return changing;
  }

  /** Heads follow the pointer. True while one of them still turns. */
  private lookAround(seconds: number, lively: boolean): boolean {
    const turn = 1 - Math.exp(-seconds * 7);
    let moving = lively;
    this.walkers.forEach((who, i) => {
      let to = 0;
      if (lively && this.pointer && who.stride < 0.2) {
        const seen = Math.atan2(this.pointer.y - who.y, this.pointer.x - who.x);
        const glance = 0.25 * Math.sin(this.seconds * 1.3 + i * 2.1);
        to = Math.max(-1.3, Math.min(1.3, turned(who.face, seen) + glance));
      }
      const off = turned(who.face + to, who.head);
      who.head = who.face + to + off * (1 - turn);
      if (Math.abs(off) > 0.01) moving = true;
    });
    return moving;
  }

  protected paint(context: CanvasRenderingContext2D) {
    if (!this.room || this.wanted === 0) return;
    const { lamp } = this.room;
    const { size, angle } = this.chair();
    this.drawPool(context, lamp);
    this.drawLetters(context);
    this.drawShadows(context, this.walkers, this.size, lamp, { size, angle });
    this.drawChair(context, lamp, angle, size);
    this.drawPeople(context, this.walkers, this.size);
  }

  /** New words push the old ones away, from the left to the right. */
  private drawLetters(context: CanvasRenderingContext2D) {
    const { letters, height } = this.room as Room;
    const { path, before, since } = this.paintNow;
    const age = Math.max(0, (performance.now() - since) / REPAINT_MS);
    context.fillStyle = this.inks.paint;
    if (age >= 1) {
      context.fill(path);
      return;
    }
    const [from, to] = [letters.x - 4, letters.x + letters.width + 4];
    const edge = from + (to - from) * (1 - (1 - age) ** 3);
    const reveal = (paint: Path2D, left: number, right: number) => {
      context.save();
      context.beginPath();
      context.rect(left, 0, right - left, height);
      context.clip();
      context.fill(paint);
      context.restore();
    };
    reveal(path, from, edge);
    reveal(before, edge, to);
  }
}

function shuffled<T>(all: T[], rand: () => number): T[] {
  return all
    .map((one) => ({ one, at: rand() }))
    .sort((a, b) => a.at - b.at)
    .map(({ one }) => one);
}
