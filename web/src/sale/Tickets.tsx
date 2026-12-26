import type { Ticket } from "../lib/api";
import type { Hall } from "./hall";

/** Paper that hangs from the slot of a printer. */
export function Tickets(props: { tickets: Ticket[]; hall: Hall; saleName: string }) {
  return (
    <div className="wrap tickets">
      <h2>Your {props.tickets.length === 1 ? "ticket" : "tickets"}</h2>
      <ul className="ticket-list">
        {props.tickets.map((ticket) => {
          const { section, row, col } = props.hall.place(ticket.seatNo);
          const number = ticket.ticketId.slice(-12);
          return (
            <li key={ticket.ticketId} className="ticket">
              <div className="paper">
                <p className="ticket-name">
                  {props.saleName}
                  <img src="/seat.svg" width="28" height="28" alt="" />
                </p>
                <dl>
                  <Fact name="Section" value={section.name} />
                  <Fact name="Row" value={row} />
                  <Fact name="Seat" value={col} />
                </dl>
                <div className="ticket-stub">
                  <svg viewBox="0 0 100 20" preserveAspectRatio="none" aria-hidden="true">
                    <path d={bars(number)} />
                  </svg>
                  {number}
                </div>
              </div>
            </li>
          );
        })}
      </ul>
    </div>
  );
}

function Fact({ name, value }: { name: string; value: string | number }) {
  return (
    <div className="fact">
      <dt>{name}</dt>
      <dd className="big">{value}</dd>
    </div>
  );
}

/** The number of the ticket as bars: every digit is a bar and a gap, each 1 to 4 wide. */
function bars(number: string): string {
  const widths = [...number].flatMap((digit) => {
    const value = Number.parseInt(digit, 16) || 0;
    return [1 + (value >> 2), 1 + (value & 3)];
  });
  const unit = 100 / (widths.reduce((sum, width) => sum + width, 0) - (widths.at(-1) ?? 0));
  let x = 0;
  return widths
    .map((width, i) => {
      const from = x;
      x += width * unit;
      return i % 2 === 0
        ? `M${from.toFixed(2)} 0h${(width * unit).toFixed(2)}v20H${from.toFixed(2)}Z`
        : "";
    })
    .join("");
}
