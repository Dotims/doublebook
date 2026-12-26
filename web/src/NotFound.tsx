import { useEffect, useRef } from "react";
import type { Crowd } from "./crowd/Crowd";
import { Link } from "./lib/router";
import { Arena } from "./race/Arena";

const LOST = 90;

export function NotFound() {
  const crowd = useRef<Crowd | null>(null);
  useEffect(() => crowd.current?.stand(["404"], LOST), []);
  return (
    <section className="opening lost">
      <h1>No such seat in this house</h1>
      <Arena
        crowd={crowd}
        label="People stand in the shape of the number 404, next to an empty chair"
      />
      <p className="lead">
        <Link href="/">Go to the race for one seat</Link> or{" "}
        <Link href="/sale">look at the hall</Link>.
      </p>
    </section>
  );
}
