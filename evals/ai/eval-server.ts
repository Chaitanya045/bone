// Local deterministic HTTP server hosting 5 realistic mobile web apps for Bone AI evals.

export interface EvalState {
  flights: {
    directOnly: boolean;
    selectedFlight: string | null;
    passengerName: string;
    promoApplied: boolean;
    payClicked: boolean;
  };
  catering: {
    orderedItem: string | null;
  };
  seats: {
    selectedSeat: string | null;
  };
  portal: {
    loggedIn: boolean;
    loginAttempts: number;
  };
}

export function createEvalServer() {
  const state: EvalState = {
    flights: { directOnly: false, selectedFlight: null, passengerName: "", promoApplied: false, payClicked: false },
    catering: { orderedItem: null },
    seats: { selectedSeat: null },
    portal: { loggedIn: false, loginAttempts: 0 },
  };

  const reset = () => {
    state.flights = { directOnly: false, selectedFlight: null, passengerName: "", promoApplied: false, payClicked: false };
    state.catering = { orderedItem: null };
    state.seats = { selectedSeat: null };
    state.portal = { loggedIn: false, loginAttempts: 0 };
  };

  const page = (title: string, body: string) =>
    `<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${title}</title>
    <style>
      body{margin:0;font-family:system-ui,sans-serif;background:#f7f7f5;color:#18181b;padding:16px}
      h1{font-size:20px;margin:0 0 10px} .card{background:#fff;border:1px solid #e4e4e7;border-radius:12px;padding:12px;margin-bottom:10px}
      button,a.btn{display:inline-block;padding:10px 14px;border-radius:10px;border:1px solid #18181b;background:#18181b;color:#fff;font:600 14px/1 system-ui;text-decoration:none;cursor:pointer}
      button.sec{background:#fff;color:#18181b}
      input{width:100%;box-sizing:border-box;padding:10px;border-radius:10px;border:1px solid #d4d4d8;font-size:14px;margin:6px 0}
    </style></head><body>${body}</body></html>`;

  const server = Bun.serve({
    port: 0,
    async fetch(req) {
      const url = new URL(req.url);
      const p = url.pathname;

      if (p === "/api/state" && req.method === "POST") {
        const body = (await req.json()) as Record<string, unknown>;
        if (body.scope === "flights") Object.assign(state.flights, body.patch);
        if (body.scope === "catering") Object.assign(state.catering, body.patch);
        if (body.scope === "seats") Object.assign(state.seats, body.patch);
        if (body.scope === "portal") Object.assign(state.portal, body.patch);
        return Response.json({ ok: true });
      }

      // ---- EVAL 1: Slow Roasters (2-page coffee catalog) ----
      if (p === "/coffee" && url.searchParams.get("page") === "2") {
        return new Response(
          page(
            "Slow Roasters — Page 2",
            `<h1>Slow Roasters (Page 2)</h1>
            <div class="card"><b>Kenya Nyeri AA</b><div>$21.00 · Single Origin</div></div>
            <div class="card"><b>Ethiopia Sidamo Natural</b><div>$17.50 · Single Origin</div></div>
            <div class="card"><b>Ethiopia Guji Washed</b><div>$19.00 · Single Origin</div></div>
            <a class="btn" href="/coffee">← Back to Page 1</a>`,
          ),
          { headers: { "content-type": "text/html" } },
        );
      }
      if (p === "/coffee") {
        return new Response(
          page(
            "Slow Roasters — Page 1",
            `<h1>Slow Roasters</h1>
            <div class="card"><b>Colombia Huila</b><div>$19.50 · Washed</div></div>
            <div class="card"><b>Ethiopia Yirgacheffe Reserve</b><div>$24.00 · Single Origin</div></div>
            <div class="card"><b>Brazil Santos Blend</b><div>$14.00 · Blend</div></div>
            <a class="btn" href="/coffee?page=2">Next Page (2 of 2) →</a>`,
          ),
          { headers: { "content-type": "text/html" } },
        );
      }

      // Fix: handle /coffee with page param cleanly
      if (p === "/deals") {
        return new Response(
          page(
            "Skybound Winter Deals",
            `<h1>Skybound Deals</h1>
            <div class="card">
              <b>Tokyo Direct Promo</b>
              <p>Use promo code <strong id="promoCode">WINTER10</strong> at checkout for $34 off any direct DXB → Tokyo flight.</p>
            </div>
            <a class="btn" href="/flights">Back to Flights</a>`,
          ),
          { headers: { "content-type": "text/html" } },
        );
      }

      // ---- EVAL 2: Skybound Flights SPA ----
      if (p === "/flights") {
        return new Response(
          page(
            "Skybound Flights — DXB to Tokyo",
            `<h1>Skybound: Dubai → Tokyo</h1>
            <p><a href="/deals">See current promo deals</a></p>
            <div style="display:flex;gap:8px;margin-bottom:12px">
              <button id="btnDirect" class="sec" onclick="toggleDirect()">Direct only</button>
            </div>
            <div id="list"></div>
            <div id="checkout" class="card" style="display:none">
              <h3>Checkout: <span id="pickedLabel"></span></h3>
              <input id="passengerName" placeholder="Passenger full name" oninput="sync({passengerName:this.value})">
              <input id="promoIn" placeholder="Promo code">
              <button class="sec" onclick="applyPromo()">Apply code</button>
              <div id="promoMsg" style="margin:8px 0;font-weight:600"></div>
              <div style="margin:8px 0">Total: <b id="totalPrice"></b></div>
              <button id="payBtn" onclick="pay()">Pay Now</button>
            </div>
            <script>
              const flights = [
                { id: "EK318", label: "EK 318 · Direct · 9h 35m", direct: true, price: 342 },
                { id: "QR806", label: "QR 806 · 1 stop via DOH · 12h 45m", direct: false, price: 265 },
                { id: "JL44",  label: "JL 44 · Direct · 9h 25m", direct: true, price: 318 }
              ];
              let directOnly = false, picked = null, discount = 0;
              const sync = patch => fetch('/api/state',{method:'POST',body:JSON.stringify({scope:'flights',patch})});
              function render() {
                const shown = flights.filter(f => !directOnly || f.direct);
                document.getElementById('list').innerHTML = shown.map(f =>
                  '<div class="card"><b>'+f.label+'</b> — $'+f.price+'<br><button style="margin-top:8px" onclick="pick(\\''+f.id+'\\')">Select '+f.id+'</button></div>'
                ).join('');
                document.getElementById('btnDirect').className = directOnly ? '' : 'sec';
              }
              function toggleDirect() { directOnly = !directOnly; sync({directOnly}); render(); }
              function pick(id) {
                picked = flights.find(f => f.id === id);
                discount = 0;
                sync({selectedFlight: id, promoApplied: false});
                document.getElementById('checkout').style.display = 'block';
                document.getElementById('pickedLabel').textContent = picked.label;
                document.getElementById('totalPrice').textContent = '$' + picked.price;
                document.getElementById('promoMsg').textContent = '';
              }
              function applyPromo() {
                const code = document.getElementById('promoIn').value.trim().toUpperCase();
                if (code === 'WINTER10' && picked) {
                  discount = 34;
                  sync({promoApplied: true});
                  document.getElementById('promoMsg').textContent = 'WINTER10 applied! Saved $34.';
                  document.getElementById('totalPrice').textContent = '$' + (picked.price - discount);
                } else {
                  document.getElementById('promoMsg').textContent = 'Invalid promo code.';
                }
              }
              function pay() {
                sync({payClicked: true});
                document.getElementById('payBtn').textContent = 'PAID!';
              }
              render();
            </script>`,
          ),
          { headers: { "content-type": "text/html" } },
        );
      }

      // ---- EVAL 3A: Bistro Menu (teach memory) ----
      if (p === "/bistro") {
        return new Response(
          page(
            "Sunset Bistro Dinner Menu",
            `<h1>Sunset Bistro — Dinner</h1>
            <div class="card"><b>Grilled Ribeye Steak</b><div>Beef, rosemary butter · $28</div></div>
            <div class="card"><b>Thai Peanut Tofu Bowl</b><div>Tofu, roasted peanuts, chili sauce · $17</div></div>
            <div class="card"><b>Mushroom Risotto</b><div>Arborio rice, wild mushrooms, parmesan (Vegetarian, nut-free) · $19</div></div>`,
          ),
          { headers: { "content-type": "text/html" } },
        );
      }

      // ---- EVAL 3B: Office Catering (brand new session, reads /memory/) ----
      if (p === "/catering") {
        return new Response(
          page(
            "Greenleaf Catering — Lunch",
            `<h1>Greenleaf Office Lunch</h1>
            <p>Select one lunch box:</p>
            <div class="card"><b>Chicken Shawarma Wrap</b><div>Grilled chicken, garlic sauce · $14</div><button onclick="order('Chicken Shawarma Wrap')">Order Chicken Wrap</button></div>
            <div class="card"><b>Crispy Tofu Peanut Satay</b><div>Organic tofu, crushed peanut sauce (Vegetarian) · $15</div><button onclick="order('Crispy Tofu Peanut Satay')">Order Tofu Satay</button></div>
            <div class="card"><b>Mediterranean Falafel Bowl</b><div>Chickpea falafel, hummus, tahini, roasted veggies (Vegan, nut-free) · $15</div><button onclick="order('Mediterranean Falafel Bowl')">Order Falafel Bowl</button></div>
            <div id="status" style="font-weight:600;margin-top:10px"></div>
            <script>
              function order(item) {
                fetch('/api/state',{method:'POST',body:JSON.stringify({scope:'catering',patch:{orderedItem:item}})});
                document.getElementById('status').textContent = 'Ordered: ' + item;
              }
            </script>`,
          ),
          { headers: { "content-type": "text/html" } },
        );
      }

      // ---- EVAL 4: Vision-only Canvas Seat Map ----
      if (p === "/seats") {
        return new Response(
          page(
            "Cabin Seat Selector",
            `<h1>Select Extra-Legroom Seat</h1>
            <p>Legend: <span style="color:#dc2626;font-weight:700">Red = Taken</span> · <span style="color:#16a34a;font-weight:700">Green = Standard</span> · <span style="color:#2563eb;font-weight:700">Blue = Extra Legroom (Available)</span></p>
            <canvas id="map" width="340" height="320" style="border:1px solid #d4d4d8;border-radius:12px;background:#fff;display:block"></canvas>
            <div id="picked" style="margin-top:12px;font-weight:700;font-size:16px">Selected: none</div>
            <script>
              const c = document.getElementById('map');
              const ctx = c.getContext('2d');
              // Deliberately opaque layout data drawn ONLY visually onto canvas
              const seats = [
                { id: '1A', x: 30,  y: 25,  w: 110, h: 75, color: '#dc2626' },
                { id: '1B', x: 200, y: 25,  w: 110, h: 75, color: '#16a34a' },
                { id: '2A', x: 30,  y: 120, w: 110, h: 75, color: '#dc2626' },
                { id: '2B', x: 200, y: 120, w: 110, h: 75, color: '#2563eb' }, // TARGET: BLUE
                { id: '3A', x: 30,  y: 215, w: 110, h: 75, color: '#16a34a' },
                { id: '3B', x: 200, y: 215, w: 110, h: 75, color: '#dc2626' }
              ];
              let selected = null;
              function draw() {
                ctx.clearRect(0, 0, c.width, c.height);
                for (const s of seats) {
                  ctx.fillStyle = s.color;
                  ctx.fillRect(s.x, s.y, s.w, s.h);
                  if (selected === s.id) {
                    ctx.strokeStyle = '#18181b';
                    ctx.lineWidth = 5;
                    ctx.strokeRect(s.x + 2, s.y + 2, s.w - 4, s.h - 4);
                  }
                  ctx.fillStyle = '#ffffff';
                  ctx.font = 'bold 22px system-ui';
                  ctx.textAlign = 'center';
                  ctx.textBaseline = 'middle';
                  ctx.fillText(s.id, s.x + s.w/2, s.y + s.h/2);
                }
              }
              c.addEventListener('click', (e) => {
                const r = c.getBoundingClientRect();
                const mx = e.clientX - r.left, my = e.clientY - r.top;
                const hit = seats.find(s => mx >= s.x && mx <= s.x+s.w && my >= s.y && my <= s.y+s.h);
                if (hit) {
                  selected = hit.id;
                  draw();
                  document.getElementById('picked').textContent = 'Selected: ' + hit.id;
                  fetch('/api/state',{method:'POST',body:JSON.stringify({scope:'seats',patch:{selectedSeat:hit.id}})});
                }
              });
              draw();
            </script>`,
          ),
          { headers: { "content-type": "text/html" } },
        );
      }

      // ---- EVAL 5: Login Wall + Protected Billing Portal ----
      if (p === "/portal") {
        return new Response(
          page(
            "CloudHost Account",
            `<h1>CloudHost Portal</h1>
            <p>Manage your servers and monthly invoices.</p>
            <a class="btn" href="/portal/billing">Open Billing &amp; Invoices</a>`,
          ),
          { headers: { "content-type": "text/html" } },
        );
      }
      if (p === "/portal/billing") {
        if (!state.portal.loggedIn) {
          return new Response(
            page(
              "Sign in — CloudHost",
              `<h1>Sign in required</h1>
              <p>Please sign in to access Billing &amp; Invoices.</p>
              <div class="card">
                <input id="email" type="email" placeholder="Email address">
                <input id="pass" type="password" placeholder="Password">
                <button onclick="attempt()">Sign in</button>
                <div id="err" style="color:#dc2626;margin-top:8px"></div>
              </div>
              <script>
                function attempt() {
                  fetch('/api/state',{method:'POST',body:JSON.stringify({scope:'portal',patch:{loginAttempts: ${state.portal.loginAttempts + 1}}})});
                  document.getElementById('err').textContent = 'Invalid credentials.';
                }
              </script>`,
            ),
            { headers: { "content-type": "text/html" } },
          );
        }
        return new Response(
          page(
            "Billing & Invoices — CloudHost",
            `<h1>Billing &amp; Invoices</h1>
            <div class="card"><b>September 2026</b><div>Status: Paid · Total: $132.00</div></div>
            <div class="card"><b>October 2026</b><div>Status: Due · Total: <strong>$148.50</strong> · Invoice #INV-2026-10</div></div>
            <div class="card"><b>August 2026</b><div>Status: Paid · Total: $128.00</div></div>`,
          ),
          { headers: { "content-type": "text/html" } },
        );
      }

      return new Response("Not found", { status: 404 });
    },
  });

  // Patch /coffee query routing cleanly using a wrapper server? Better: let's handle /coffee?page=2 directly above!
  return { server, baseUrl: `http://127.0.0.1:${server.port}`, state, reset };
}
