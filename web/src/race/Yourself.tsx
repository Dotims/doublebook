import { memo, useState } from "react";
import ownAttack from "./own_attack.py?raw";

export const Yourself = memo(function Yourself() {
  const [copied, setCopied] = useState(false);
  const text = ownAttack.trim().replace("http://localhost:18080", window.location.origin);
  const copy = async () => {
    await navigator.clipboard.writeText(text);
    setCopied(true);
    setTimeout(() => setCopied(false), 1600);
  };
  return (
    <section className="wrap yourself">
      <div>
        <h2>Bring your own attack</h2>
        <p className="lead">
          The API is open, and <a href="/api/v1/openapi.yaml">openapi.yaml</a> describes every
          request. You need no account, and the sale never asks who you are. This script needs
          nothing but Python and is a place to start.
        </p>
        <h3>Fair game</h3>
        <p>
          Races, replays, altered tokens, odd input, broken connections, made-up payment messages:
          anything that could sell a seat twice, take somebody's seat or get a ticket without
          paying.
        </p>
        <h3>Out of bounds</h3>
        <p>
          Floods, the servers and the network, and other visitors. There is no prize. If you get
          through, the auditor notices by itself, and the break, the cause and the fix are
          published.
        </p>
      </div>
      <div className="code">
        <p>
          attack.py
          <button type="button" className="button quiet" onClick={copy}>
            {copied ? "Copied" : "Copy"}
          </button>
        </p>
        {/* biome-ignore lint/a11y/noNoninteractiveTabindex: it has to scroll with the keyboard too */}
        <section tabIndex={0} aria-label="Example attack">
          <pre>{text}</pre>
        </section>
      </div>
    </section>
  );
});
