import { memo, useState } from "react";
import { millis } from "../lib/format";
import type { Lane } from "./model";
import { verdictOf } from "./Strip";

/** The same race as a table, for those who cannot or do not want to read the drawing. */
export const AllRequests = memo(function AllRequests({ lanes }: { lanes: Lane[] }) {
  const [open, setOpen] = useState(false);
  return (
    <details className="requests" onToggle={(event) => setOpen(event.currentTarget.open)}>
      <summary>All {lanes.length} requests as a table</summary>
      {open && (
        // biome-ignore lint/a11y/noNoninteractiveTabindex: it has to scroll with the keyboard too
        <section className="table-scroll" tabIndex={0} aria-label="All requests">
          <table>
            <thead>
              <tr>
                <th scope="col">Buyer</th>
                <th scope="col">What happened</th>
                <th scope="col">Sent after</th>
                <th scope="col">Answered after</th>
                <th scope="col">Time in line</th>
              </tr>
            </thead>
            <tbody>
              {lanes.map((lane) => (
                <tr key={lane.shot.buyer}>
                  <th scope="row">{lane.shot.buyer + 1}</th>
                  <td>{verdictOf(lane)}</td>
                  <td>{millis(lane.start)}</td>
                  <td>{millis(lane.end)}</td>
                  <td>
                    {lane.shot.phases.lock === undefined ? "" : millis(lane.shot.phases.lock)}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>
      )}
    </details>
  );
});
