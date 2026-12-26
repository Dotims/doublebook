import { CHAIR, HEADS, type Shape, SITTING } from "../crowd/figure";

type State = "free" | "held" | "sold" | "you";

/** A seat as on the map. The stage is below it. */
export function SeatIcon({ state, guest }: { state: State; guest?: number }) {
  return (
    <svg
      className="seat-icon"
      data-state={state}
      data-guest={guest}
      viewBox="-1.1 -1 2.2 2"
      aria-hidden="true"
    >
      {state === "you" && <circle r="1.75" />}
      <g transform="rotate(90)">
        <Parts of={CHAIR} />
        {(state === "sold" || state === "you" || guest) && (
          <g className="sitting">
            <g transform="translate(-0.2 0) scale(0.86)">
              <Parts of={[...SITTING, ...HEADS[guest ? guest - 1 : 0]]} />
            </g>
          </g>
        )}
      </g>
    </svg>
  );
}

const Parts = ({ of }: { of: Shape[] }) =>
  of.map(({ ink, path }) => <path key={path} className={`ink-${ink}`} d={path} />);
