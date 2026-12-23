import type { Ticket } from "../lib/api";
import type { Hall } from "./hall";

export function Tickets(props: { tickets: Ticket[]; hall: Hall; saleName: string }) {
  return (
    <div className="tickets">
      <h2>Your {props.tickets.length === 1 ? "ticket" : "tickets"}</h2>
      <ul>
        {props.tickets.map((ticket) => {
          const { section, row, col } = props.hall.place(ticket.seatNo);
          return (
            <li key={ticket.ticketId} className="ticket">
              <dl>
                <Fact name="Section" value={section.name} />
                <Fact name="Row" value={row} />
                <Fact name="Seat" value={col} />
              </dl>
              <p>
                {props.saleName}
                <span>{ticket.ticketId.slice(-12)}</span>
              </p>
            </li>
          );
        })}
      </ul>
    </div>
  );
}

function Fact({ name, value }: { name: string; value: string | number }) {
  return (
    <div>
      <dt>{name}</dt>
      <dd className="big">{value}</dd>
    </div>
  );
}
