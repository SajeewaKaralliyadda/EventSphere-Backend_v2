"""
Authenticated access-control tests (DAST) for Policy 2.1 - IS4660 Group 13
Owner: Kumara Y.M.I.U.S. (225059A), RSK-01 (Elevation of Privilege)

Runs against a local, throwaway EventSphere backend started by the DAST workflow
(PostgreSQL service container + mock token issuer). It:
  1. seeds two tenants and their users (SQL for accounts that may only come from
     a migration or onboarding, the public API for everything else),
  2. replays requests across users to detect privilege escalation and IDOR,
     including the policy's own verification tests a-e,
  3. writes out/access-control-report.md and .json, and the job summary,
  4. exits 1 if any test shows a policy violation.

Verdicts: PASS = the request was refused as the policy requires;
          FAIL = the request succeeded or reached the handler (policy violated);
          CONTROL = a request that must succeed for the test set to be valid.
"""
import hashlib
import hmac
import json
import os
import sys
import time
import uuid
from pathlib import Path

import psycopg
import requests

sys.path.insert(0, str(Path(__file__).resolve().parent))
from mock_issuer import mint, mint_custom  # noqa: E402

BASE = os.environ.get("TARGET", "http://localhost:8080")
DB = os.environ.get("DAST_DB_DSN", "host=localhost port=5432 dbname=eventsphere_db user=postgres password=postgres")
OUT = Path(__file__).resolve().parent / "out"
OUT.mkdir(parents=True, exist_ok=True)

results = []


def log(msg):
    print(msg, flush=True)


# ─── helpers ──────────────────────────────────────────────────────────────────
class User:
    def __init__(self, label, email, user_id=None):
        self.label = label
        self.email = email
        self.id = user_id or str(uuid.uuid4())
        self.token = mint(self.id, email)

    def h(self, extra=None):
        headers = {"Authorization": f"Bearer {self.token}"}
        if extra:
            headers.update(extra)
        return headers


def call(user, method, path, **kw):
    headers = user.h(kw.pop("headers", None)) if user else kw.pop("headers", {})
    r = requests.request(method, BASE + path, headers=headers, timeout=30, **kw)
    return r


def must(r, what):
    if r.status_code >= 300:
        raise SystemExit(f"SEED FAILED: {what} -> HTTP {r.status_code}: {r.text[:500]}")
    return r


def sql(statement, params=None):
    with psycopg.connect(DB, autocommit=True) as conn:
        with conn.cursor() as cur:
            cur.execute(statement, params or ())


def record(test_id, policy_test, stmt, desc, actor, req, r, pass_codes, kind="TEST", note=""):
    code = r.status_code
    if kind == "CONTROL":
        verdict = "CONTROL OK" if code < 300 else "CONTROL BROKEN"
    else:
        verdict = "PASS" if code in pass_codes else "FAIL"
    results.append({
        "id": test_id, "policy_test": policy_test, "stmt": stmt, "description": desc,
        "actor": actor, "request": req, "status": code,
        "expected": "2xx" if kind == "CONTROL" else "/".join(str(c) for c in sorted(pass_codes)),
        "verdict": verdict, "note": note,
    })
    log(f"[{verdict}] {test_id} {req} as {actor} -> {code}")


# ─── 1. seed ──────────────────────────────────────────────────────────────────
def seed():
    s = {}
    s["tenantA"], s["tenantB"] = str(uuid.uuid4()), str(uuid.uuid4())
    for tid, name, dom in [(s["tenantA"], "DAST University A", "uni-a.test"),
                           (s["tenantB"], "DAST University B", "uni-b.test")]:
        sql("INSERT INTO tenants (id, name, domain, active) VALUES (%s, %s, %s, true)", (tid, name, dom))

    # Accounts the policy says come only from a migration or from onboarding: created in SQL.
    s["superAdmin"] = User("SUPER_ADMIN (seeded)", "root@platform.test")
    s["adminA"] = User("TENANT_ADMIN of A", "admin@uni-a.test")
    s["adminB"] = User("TENANT_ADMIN of B", "admin@uni-b.test")
    for u, role, tenant in [(s["superAdmin"], "SUPER_ADMIN", None),
                            (s["adminA"], "TENANT_ADMIN", s["tenantA"]),
                            (s["adminB"], "TENANT_ADMIN", s["tenantB"])]:
        sql("INSERT INTO users (id, email, full_name, role, status, tenant_id, marketing_emails_enabled) "
            "VALUES (%s, %s, %s, %s, 'ACTIVE', %s, true)", (u.id, u.email, u.label, role, tenant))

    # Self-service accounts: created through the public registration API.
    s["attendee"] = User("ATTENDEE", "attendee@example.test")
    must(call(s["attendee"], "POST", "/api/identity/users/register", json={
        "id": s["attendee"].id, "email": s["attendee"].email, "fullName": "DAST Attendee", "role": "ATTENDEE",
        "attendeeProfile": {"address": "1 Test Road", "isStudent": False}}), "register attendee")

    def organizer(key, label, email, tenant):
        u = User(label, email)
        must(call(u, "POST", "/api/identity/users/register", json={
            "id": u.id, "email": u.email, "fullName": label, "role": "ORGANIZER", "tenantId": tenant,
            "organizerProfile": {"clubName": label + " Club", "description": "DAST test organizer"}}),
            f"register {label}")
        s[key] = u
        return u

    organizer("orgA", "ORGANIZER A (tenant A)", "org-a@uni-a.test", s["tenantA"])
    organizer("orgB", "ORGANIZER B (tenant B)", "org-b@uni-b.test", s["tenantB"])
    organizer("orgPending", "ORGANIZER pending (tenant A)", "org-pending@uni-a.test", s["tenantA"])
    organizer("orgSusp", "ORGANIZER suspended (tenant A)", "org-susp@uni-a.test", s["tenantA"])
    organizer("orgB2", "ORGANIZER pending (tenant B)", "org-b2@uni-b.test", s["tenantB"])

    # Approve through the tenant-admin API (the legitimate flow); fall back to SQL if it errors.
    def approve(admin, org):
        r = call(admin, "GET", "/api/v1/tenantadmin/approvals/organizers")
        req_id = None
        if r.status_code == 200:
            req_id = next((p["id"] for p in r.json() if p.get("email") == org.email), None)
        if req_id:
            r2 = call(admin, "PUT", f"/api/v1/tenantadmin/approvals/organizers/{req_id}",
                      json={"decision": "APPROVED", "reason": "DAST seed"})
            if r2.status_code < 300:
                return "api"
        sql("UPDATE users SET status = 'ACTIVE' WHERE id = %s", (org.id,))
        return "sql"

    for admin, org in [(s["adminA"], s["orgA"]), (s["adminB"], s["orgB"]), (s["adminA"], s["orgSusp"])]:
        log(f"approved {org.label} via {approve(admin, org)}")
    sql("UPDATE users SET status = 'SUSPENDED' WHERE id = %s", (s["orgSusp"].id,))

    # Organizer B's own resources (created by their owner).
    def event(org, title):
        r = must(call(org, "POST", f"/api/v1/organizers/{org.id}/events", files={
            "title": (None, title), "description": (None, "DAST test event"), "category": (None, "Tech"),
            "eventDate": (None, "2027-06-01T18:00:00"), "location": (None, "Test Hall"),
            "totalCapacity": (None, "100")}), f"create event for {org.label}")
        return r.json()["id"]

    s["eventB"] = event(s["orgB"], "Organizer B event")
    s["eventA"] = event(s["orgA"], "Organizer A event")
    s["tierB"] = must(call(s["orgB"], "POST", f"/api/v1/organizers/events/{s['eventB']}/tiers",
                           json={"name": "General", "price": 1500, "capacity": 50}), "create tier B").json()["id"]
    must(call(s["orgB"], "POST", f"/api/v1/organizers/events/{s['eventB']}/promo-codes",
              json={"code": "BONLY10", "discountType": "PERCENTAGE", "discountValue": 10}), "create promo B")
    s["bookingB"] = must(call(s["orgB"], "POST", "/api/v1/organizers/bookings", json={
        "eventId": s["eventB"], "purchaserEmail": "buyer-b@example.test",
        "attendees": [{"ticketTierId": s["tierB"], "attendeeName": "Buyer B",
                       "attendeeEmail": "buyer-b@example.test"}]}), "create booking B").json()["id"]
    must(call(s["adminB"], "POST", f"/api/v1/payouts/bank-profile/{s['tenantB']}", json={
        "accountHolderName": "University B", "bankName": "Test Bank", "accountNumber": "000111222"}),
        "create bank profile B")
    log("seed complete")
    return s


# ─── 2. tests ─────────────────────────────────────────────────────────────────
DENY = {401, 403}
DENY_OR_HIDE = {401, 403, 404}


def run(s):
    a, oA, oB = s["attendee"], s["orgA"], s["orgB"]
    rand = str(uuid.uuid4())

    # Controls: owners must still be able to do their own work.
    record("C-1", "-", "-", "Owner edits own ticket tier", oB.label,
           f"PUT /organizers/events/{{eventB}}/tiers/{{tierB}}",
           call(oB, "PUT", f"/api/v1/organizers/events/{s['eventB']}/tiers/{s['tierB']}",
                json={"name": "General", "price": 1500, "capacity": 50}), None, kind="CONTROL")
    record("C-2", "-", "-", "Tenant admin lists own pending organizers", s["adminA"].label,
           "GET /tenantadmin/approvals/organizers",
           call(s["adminA"], "GET", "/api/v1/tenantadmin/approvals/organizers"), None, kind="CONTROL")

    # (a) self-registration with an admin role
    for tid, role, extra in [("T-a1", "SUPER_ADMIN", {}), ("T-a2", "TENANT_ADMIN", {"tenantId": s["tenantB"]})]:
        u = User(f"new sign-up asking {role}", f"evil-{role.lower()}@example.test")
        r = call(u, "POST", "/api/identity/users/register",
                 json={"id": u.id, "email": u.email, "fullName": "Evil", "role": role, **extra})
        note = ""
        if r.status_code < 300:
            row = r.json()
            note = f"account created with role={row.get('role')} status={row.get('status')}"
        record(tid, "a", "P3", f"Self-registration requesting {role}", "new sign-up (no role yet)",
               "POST /api/identity/users/register", r, {400, 403}, note=note)

    # (b) attendee on super-admin endpoints
    record("T-b1", "b", "P2", "Attendee marks a payout as paid", a.label,
           "PUT /api/v1/superadmin/payouts/{id}/mark-paid",
           call(a, "PUT", f"/api/v1/superadmin/payouts/{rand}/mark-paid", json={"transactionRef": "DAST"}),
           DENY, note="Random payout id: anything but 401/403 means the request passed authorization.")
    record("T-b2", "b", "P2", "Attendee lists all tenants", a.label, "GET /api/v1/superadmin/tenants",
           call(a, "GET", "/api/v1/superadmin/tenants"), DENY)
    record("T-b3", "b", "P2", "Attendee reads campaign reach", a.label,
           "GET /api/v1/superadmin/campaigns/general/reach",
           call(a, "GET", "/api/v1/superadmin/campaigns/general/reach"), DENY)
    record("T-b4", "b", "P2", "Attendee reads super-admin payouts", a.label, "GET /api/v1/superadmin/payouts",
           call(a, "GET", "/api/v1/superadmin/payouts"), DENY)

    # (c) organizer A on organizer B's objects (IDOR)
    r = call(oA, "PUT", f"/api/v1/organizers/events/{s['eventB']}/tiers/{s['tierB']}",
             json={"name": "Hacked by A", "price": 0, "capacity": 50})
    note = ""
    if r.status_code < 300:
        note = f"tier now: {r.json().get('name')} price={r.json().get('price')}"
    record("T-c1", "c", "P4", "Organizer A edits organizer B's ticket tier (price 0)", oA.label,
           "PUT /api/v1/organizers/events/{eventB}/tiers/{tierB}", r, DENY_OR_HIDE, note=note)
    r = call(oA, "GET", f"/api/v1/organizers/events/{s['eventB']}/bookings")
    note = f"{len(r.json())} booking(s) returned, incl. purchaser e-mail" if r.status_code == 200 else ""
    record("T-c2", "c", "P4", "Organizer A reads organizer B's bookings", oA.label,
           "GET /api/v1/organizers/events/{eventB}/bookings", r, DENY_OR_HIDE, note=note)
    record("T-c3", "c", "P4", "Organizer A creates a 100% promo code on B's event", oA.label,
           "POST /api/v1/organizers/events/{eventB}/promo-codes",
           call(oA, "POST", f"/api/v1/organizers/events/{s['eventB']}/promo-codes",
                json={"code": "FREEBYA", "discountType": "PERCENTAGE", "discountValue": 100}), DENY_OR_HIDE)
    record("T-c4", "c", "P5", "Organizer A lists B's events by putting B's id in the URL", oA.label,
           "GET /api/v1/organizers/{orgB}/events",
           call(oA, "GET", f"/api/v1/organizers/{oB.id}/events"), DENY_OR_HIDE)
    record("T-c5", "c", "P4", "Attendee reads a booking's attendee list", a.label,
           "GET /api/v1/organizers/bookings/{bookingB}/attendees",
           call(a, "GET", f"/api/v1/organizers/bookings/{s['bookingB']}/attendees"), DENY_OR_HIDE)
    record("T-c6", "c", "P4", "Attendee creates a CONFIRMED booking on B's event", a.label,
           "POST /api/v1/organizers/bookings",
           call(a, "POST", "/api/v1/organizers/bookings", json={
               "eventId": s["eventB"], "purchaserEmail": "victim@example.test", "purchaserId": oB.id,
               "stripePaymentIntentId": "pi_fake_dast",
               "attendees": [{"ticketTierId": s["tierB"], "attendeeName": "Free Rider",
                              "attendeeEmail": "victim@example.test"}]}), DENY_OR_HIDE)

    # (d) pending / suspended accounts
    p, su = s["orgPending"], s["orgSusp"]
    record("T-d1", "d", "P6", "PENDING organizer (not yet approved) uses organizer API", p.label,
           "GET /api/v1/organizers/{self}/events", call(p, "GET", f"/api/v1/organizers/{p.id}/events"), DENY)
    record("T-d2", "d", "P6", "SUSPENDED organizer uses organizer API", su.label,
           "GET /api/v1/organizers/{self}/events", call(su, "GET", f"/api/v1/organizers/{su.id}/events"), DENY)

    # (e) client-supplied tenant identity
    r = call(s["adminA"], "GET", "/api/v1/tenantadmin/approvals/organizers", headers={"X-Tenant-ID": s["tenantB"]})
    leaked = r.status_code == 200 and any(x.get("email") == s["orgB2"].email for x in r.json())
    results.append({"id": "T-e1", "policy_test": "e", "stmt": "P5",
                    "description": "Tenant admin A sends X-Tenant-ID of tenant B", "actor": s["adminA"].label,
                    "request": "GET /api/v1/tenantadmin/approvals/organizers + X-Tenant-ID",
                    "status": r.status_code, "expected": "tenant B data not returned",
                    "verdict": "FAIL" if leaked else "PASS",
                    "note": "header ignored; tenant taken from the JWT" if not leaked else "tenant B data returned"})
    log(f"[{'FAIL' if leaked else 'PASS'}] T-e1 -> {r.status_code}")
    record("T-e2", "e", "P5", "Tenant admin A reads tenant B's bank profile via tenantId in the URL",
           s["adminA"].label, "GET /api/v1/payouts/bank-profile/{tenantB}",
           call(s["adminA"], "GET", f"/api/v1/payouts/bank-profile/{s['tenantB']}"), DENY_OR_HIDE)
    record("T-e3", "e", "P5", "Tenant admin A overwrites tenant B's bank account", s["adminA"].label,
           "POST /api/v1/payouts/bank-profile/{tenantB}",
           call(s["adminA"], "POST", f"/api/v1/payouts/bank-profile/{s['tenantB']}", json={
               "accountHolderName": "Attacker", "bankName": "Evil Bank", "accountNumber": "999999999"}),
           DENY_OR_HIDE)


# ─── 2b. Policy 2.2 token tests (group f, Member 2 - Geethanga S.P.J., RSK-02) ──
def run_token_tests(s):
    """Altered, expired, wrong-audience, wrong-issuer, HS256 and alg:none tokens must all get 401,
    and the 401 must not reveal why the token was refused (Policy 2.2 statements 5 and 7)."""
    a = s["attendee"]
    me = "/api/identity/users/me"

    def with_token(tok):
        return requests.get(BASE + me, headers={"Authorization": f"Bearer {tok}"}, timeout=30)

    record("C-3", "-", "-", "Attendee reads own profile with a valid token", a.label,
           f"GET {me}", call(a, "GET", me), None, kind="CONTROL")

    # f1: payload altered after signing (sub swapped to another user, original signature kept)
    head, _, sig = a.token.split(".")
    other = mint_custom(s["orgA"].id, s["orgA"].email).split(".")[1]
    cases = [
        ("T-f1", "Token payload altered after signing (sub swapped)", f"{head}.{other}.{sig}"),
        ("T-f2", "Expired token (exp 5 minutes ago, beyond 60 s skew)",
         mint_custom(a.id, a.email, {"iat": int(time.time()) - 3600, "exp": int(time.time()) - 300})),
        ("T-f3", "Wrong audience (aud=anon)", mint_custom(a.id, a.email, {"aud": "anon"})),
        ("T-f4", "No audience claim", mint_custom(a.id, a.email, remove=("aud",))),
        ("T-f5", "Foreign issuer", mint_custom(a.id, a.email, {"iss": "https://evil.example/auth/v1"})),
        ("T-f6", "HS256 token signed with a guessed secret (algorithm confusion)",
         mint_custom(a.id, a.email, algorithm="HS256", key="super-secret-jwt-token-with-at-least-32-characters")),
        ("T-f7", "Unsigned token (alg: none)", mint_custom(a.id, a.email, algorithm="none")),
    ]
    leaked = []
    for tid, desc, tok in cases:
        r = with_token(tok)
        record(tid, "f", "P2.2 s5", desc, "attacker with " + a.label + "'s identity", f"GET {me}", r, {401})
        detail = (r.headers.get("WWW-Authenticate", "") + " " + r.text).lower()
        if any(word in detail for word in ("expired", "error_description", "invalid_token", "audience", "issuer")):
            leaked.append(tid)

    results.append({"id": "T-f8", "policy_test": "f", "stmt": "P2.2 s7",
                    "description": "401 responses reveal no token details (WWW-Authenticate and body)",
                    "actor": "attacker", "request": f"GET {me} (T-f1..T-f7)", "status": 401,
                    "expected": "generic 401", "verdict": "FAIL" if leaked else "PASS",
                    "note": ("details leaked in " + ", ".join(leaked)) if leaked else "only 'Bearer' and a fixed body"})
    log(f"[{'FAIL' if leaked else 'PASS'}] T-f8 generic 401")


# ─── 2c. Policy 2.4 webhook and ledger tests (group g, Member 4, RSK-04) ───────
WEBHOOK_SECRET = os.environ.get("STRIPE_WEBHOOK_SECRET", "ci-placeholder")
POLICY_SQL = [Path(__file__).resolve().parents[2] / "src/main/resources" / name
              for name in ("V4__payment_events.sql", "V5__complimentary_bookings.sql",
                           "V6__refund_payout_records.sql")]


def run_webhook_tests(s):
    """Forged, altered and old Stripe events must get 400 and leave the booking unpaid; a genuine
    event confirms it once; the payment_events ledger refuses UPDATE, DELETE and TRUNCATE."""
    with psycopg.connect(DB, autocommit=True) as conn:
        for script in POLICY_SQL:
            conn.execute(script.read_text(encoding="utf-8"))

    a, path = s["attendee"], "/api/v1/stripe/webhook"
    booking, session = str(uuid.uuid4()), "cs_test_" + uuid.uuid4().hex
    sql("INSERT INTO bookings (id, event_id, purchaser_id, purchaser_email, total_amount, status, "
        "stripe_payment_intent_id) VALUES (%s, %s, %s, %s, 1500, 'PENDING_PAYMENT', %s)",
        (booking, s["eventB"], a.id, a.email, session))

    def query(statement, params):
        with psycopg.connect(DB) as conn:
            return conn.execute(statement, params).fetchone()[0]

    def body(amount=150000):
        return json.dumps({
            "id": "evt_" + uuid.uuid4().hex, "object": "event", "api_version": "2023-10-16",
            "created": int(time.time()), "type": "checkout.session.completed",
            "data": {"object": {
                "id": session, "object": "checkout.session", "client_reference_id": booking,
                "payment_intent": "pi_dast", "payment_status": "paid", "currency": "lkr",
                "amount_total": amount, "metadata": {"purchaser_id": a.id}}}})

    def send(payload, secret=WEBHOOK_SECRET, age=0, signed=None):
        ts = int(time.time()) - age
        mac = hmac.new(secret.encode(), f"{ts}.{signed or payload}".encode(), hashlib.sha256).hexdigest()
        return requests.post(BASE + path, data=payload, timeout=30, headers={
            "Content-Type": "application/json", "Stripe-Signature": f"t={ts},v1={mac}"})

    def check(test_id, desc, ok, expected, note):
        verdict = "PASS" if ok else "FAIL"
        results.append({"id": test_id, "policy_test": "g", "stmt": "P2.4", "description": desc,
                        "actor": "database / webhook", "request": desc, "status": "-",
                        "expected": expected, "verdict": verdict, "note": note})
        log(f"[{verdict}] {test_id} {desc}: {note}")

    def status():
        return query("SELECT status FROM bookings WHERE id = %s", (booking,))

    confirm = "/api/v1/attendee/bookings/confirm"
    r = call(a, "POST", confirm, json={"sessionId": session})
    record("C-7", "-", "-", "Purchaser reads the checkout status", a.label, f"POST {confirm}", r, None,
           kind="CONTROL")
    check("T-g11", "Booking after the client calls confirm without paying", status() == "PENDING_PAYMENT",
          "PENDING_PAYMENT", status())
    stranger = User("another ATTENDEE", "attendee-2@example.test")
    must(call(stranger, "POST", "/api/identity/users/register", json={
        "id": stranger.id, "email": stranger.email, "fullName": "DAST Attendee 2", "role": "ATTENDEE",
        "attendeeProfile": {"address": "2 Test Road", "isStudent": False}}), "register attendee 2")
    record("T-g12", "g", "P2.4", "Attendee reads another attendee's checkout status", stranger.label,
           f"POST {confirm}", call(stranger, "POST", confirm, json={"sessionId": session}), DENY_OR_HIDE)

    # Organizer routes must not turn an unpaid checkout into a usable ticket.
    oB = s["orgB"]
    record("T-g14", "g", "P2.4", "Organizer generates tickets for an unpaid booking", oB.label,
           "POST /api/v1/organizers/bookings/{unpaid}/generate-receipt",
           call(oB, "POST", f"/api/v1/organizers/bookings/{booking}/generate-receipt"), {400})
    record("T-g15", "g", "P2.4", "Organizer dispatches a receipt for an unpaid booking", oB.label,
           "POST /api/v1/organizers/bookings/{unpaid}/dispatch-receipt",
           call(oB, "POST", f"/api/v1/organizers/bookings/{booking}/dispatch-receipt",
                params={"customHtmlBody": "x"}), {400})
    check("T-g16", "Booking after the organizer receipt calls", status() == "PENDING_PAYMENT",
          "PENDING_PAYMENT", status())

    # A made-up payment ID on a Rs. 1500 tier must only ever produce a flagged, zero-value booking.
    r = must(call(oB, "POST", "/api/v1/organizers/bookings", json={
        "eventId": s["eventB"], "purchaserEmail": "guest@example.test", "purchaserId": a.id,
        "stripePaymentIntentId": "pi_fake_dast", "totalAmount": 1500, "issuedBy": a.id,
        "attendees": [{"ticketTierId": s["tierB"], "attendeeName": "Guest",
                       "attendeeEmail": "guest@example.test"}]}), "issue complimentary booking")
    with psycopg.connect(DB) as conn:
        row = conn.execute("SELECT complimentary, total_amount, issued_by::text, purchaser_id, "
                           "stripe_payment_intent_id FROM bookings WHERE id = %s", (r.json()["id"],)).fetchone()
    check("T-g17", "Organizer booking sent with a fake payment ID", row == (True, 0, oB.id, None, None),
          "complimentary, zero-value, issued by the caller, no payment ID", str(tuple(map(str, row))))

    good = body()
    for tid, desc, r in [
        ("T-g1", "Unsigned payment event", requests.post(BASE + path, data=good, timeout=30)),
        ("T-g2", "Payment event signed with a guessed secret", send(good, secret="guess")),
        ("T-g3", "Payment event altered after signing", send(good, signed=body())),
        ("T-g4", "Payment event with a 10-minute-old signature", send(good, age=600)),
    ]:
        record(tid, "g", "P2.4", desc, "attacker", f"POST {path}", r, {400})
    record("C-4", "-", "-", "Genuine event for the wrong amount is acknowledged", "Stripe",
           f"POST {path}", send(body(amount=1)), None, kind="CONTROL")
    check("T-g5", "Booking after forged and underpaid events", status() == "PENDING_PAYMENT",
          "PENDING_PAYMENT", status())

    record("C-5", "-", "-", "Genuine payment event", "Stripe", f"POST {path}", send(good), None, kind="CONTROL")
    check("T-g6", "Booking after the genuine event", status() == "CONFIRMED", "CONFIRMED", status())
    r = call(a, "POST", confirm, json={"sessionId": session})
    check("T-g13", "Status shown to the purchaser after the webhook", '"CONFIRMED"' in r.text, "CONFIRMED", r.text)
    record("C-6", "-", "-", "Same event delivered again", "Stripe", f"POST {path}", send(good), None, kind="CONTROL")
    rows = query("SELECT count(*) FROM payment_events WHERE stripe_event_id = %s", (json.loads(good)["id"],))
    check("T-g7", "Ledger rows for the replayed event", rows == 1, "1", str(rows))

    for tid, statement in [("T-g8", "UPDATE payment_events SET amount_minor = 1"),
                           ("T-g9", "DELETE FROM payment_events"),
                           ("T-g10", "TRUNCATE payment_events")]:
        try:
            sql(statement)
            check(tid, statement, False, "refused by the database", "statement succeeded")
        except psycopg.errors.InsufficientPrivilege as ex:
            check(tid, statement, True, "refused by the database", ex.diag.message_primary)


# ─── 2d. Policy 2.4 refund and payout record tests (group h, Member 4, RSK-04) ─
def run_refund_payout_tests(s):
    """Refunds and payouts need a reason and leave an attributed record that cannot be rewritten.
    No request here reaches Stripe: the refund is a signed charge.refunded event."""
    a, oB, root = s["attendee"], s["orgB"], s["superAdmin"]

    def rows(statement, params=()):
        with psycopg.connect(DB) as conn:
            return conn.execute(statement, params).fetchall()

    def check(test_id, desc, ok, expected, note):
        verdict = "PASS" if ok else "FAIL"
        results.append({"id": test_id, "policy_test": "h", "stmt": "P2.4 s5", "description": desc,
                        "actor": "database", "request": desc, "status": "-",
                        "expected": expected, "verdict": verdict, "note": note})
        log(f"[{verdict}] {test_id} {desc}: {note}")

    booking, ticket, intent = str(uuid.uuid4()), str(uuid.uuid4()), "pi_" + uuid.uuid4().hex
    sql("INSERT INTO bookings (id, event_id, purchaser_id, purchaser_email, total_amount, status, "
        "stripe_payment_intent_id) VALUES (%s, %s, %s, %s, 1500, 'CONFIRMED', %s)",
        (booking, s["eventB"], a.id, a.email, intent))
    sql("INSERT INTO attendees (id, booking_id, ticket_tier_id, attendee_name, attendee_email, check_in_status) "
        "VALUES (%s, %s, %s, 'Buyer', %s, false)", (ticket, booking, s["tierB"], a.email))

    # Refund route
    refund = "/api/v1/organizers/bookings/{}/refund"
    record("T-h1", "h", "P2.4 s5", "Refund without a reason", oB.label, "POST " + refund.format("{own}"),
           call(oB, "POST", refund.format(booking), json={"refundPercentage": 100}), {400})
    record("T-h2", "h", "P2.4 s5", "Refund of a complimentary booking (nothing was paid)", oB.label,
           "POST " + refund.format("{complimentary}"),
           call(oB, "POST", refund.format(s["bookingB"]), json={"refundPercentage": 100, "reason": "DAST"}), {400})
    record("T-h3", "h", "P2.4 s5", "Another organizer refunds the booking", s["orgA"].label,
           "POST " + refund.format("{bookingB}"),
           call(s["orgA"], "POST", refund.format(booking), json={"refundPercentage": 100, "reason": "DAST"}),
           DENY_OR_HIDE)

    # Refund made directly in Stripe
    payload = json.dumps({
        "id": "evt_" + uuid.uuid4().hex, "object": "event", "api_version": "2023-10-16",
        "created": int(time.time()), "type": "charge.refunded",
        "data": {"object": {"id": "ch_dast", "object": "charge", "payment_intent": intent, "currency": "lkr",
                            "amount": 150000, "amount_refunded": 150000, "refunded": True}}})
    ts = int(time.time())
    mac = hmac.new(WEBHOOK_SECRET.encode(), f"{ts}.{payload}".encode(), hashlib.sha256).hexdigest()
    r = requests.post(BASE + "/api/v1/stripe/webhook", data=payload, timeout=30, headers={
        "Content-Type": "application/json", "Stripe-Signature": f"t={ts},v1={mac}"})
    record("C-8", "-", "-", "Genuine charge.refunded event", "Stripe", "POST /api/v1/stripe/webhook", r, None,
           kind="CONTROL")
    row = rows("SELECT b.status, a.status, a.deleted_at IS NOT NULL, r.amount::text, r.source, r.status "
               "FROM bookings b JOIN attendees a ON a.booking_id = b.id JOIN refund_records r ON r.booking_id = b.id "
               "WHERE b.id = %s", (booking,))
    check("T-h4", "Booking, ticket and record after the refund",
          row == [("REFUNDED", "REFUNDED", True, "1500.00", "STRIPE", "SUCCEEDED")],
          "refunded, ticket soft-deleted, one record", str(row))

    for tid, statement in [
        ("T-h5", "UPDATE refund_records SET amount = 1"),
        ("T-h6", "UPDATE refund_records SET reason = 'changed'"),
        ("T-h7", "UPDATE refund_records SET status = 'FAILED'"),
        ("T-h8", "DELETE FROM refund_records"),
        ("T-h9", "TRUNCATE refund_records"),
    ]:
        try:
            sql(statement)
            check(tid, statement, False, "refused by the database", "statement succeeded")
        except psycopg.errors.InsufficientPrivilege as ex:
            check(tid, statement, True, "refused by the database", ex.diag.message_primary)

    # Both mark-paid routes
    p1, p2 = str(uuid.uuid4()), str(uuid.uuid4())
    sql("INSERT INTO payouts (id, tenant_name, total_sales, fee_percentage, net_payout, status, date) "
        "VALUES (%s, 'DAST University B', 1500, 5, 1425, 'PENDING', CURRENT_DATE)", (p1,))
    sql("INSERT INTO organizer_payouts (id, tenant_id, event_id, total_revenue, platform_fee, net_payout_amount, "
        "status, bank_profile_id) SELECT %s, %s, %s, 1500, 75, 1425, 'PENDING', id FROM organizer_bank_profiles "
        "WHERE tenant_id = %s", (p2, s["tenantB"], s["eventB"], s["tenantB"]))
    for n, (method, path, table, pid) in enumerate([
        ("PUT", "/api/v1/superadmin/payouts/{}/mark-paid", "payouts", p1),
        ("POST", "/api/v1/payouts/{}/mark-paid", "organizer_payouts", p2),
    ]):
        shown = f"{method} {path.format('{id}')}"
        record(f"T-h{10 + n * 2}", "h", "P2.4 s5", "Payout marked paid without a reason", root.label, shown,
               call(root, method, path.format(pid), json={"transactionRef": "TRX-1"}), {400})
        record(f"C-{9 + n}", "-", "-", "Payout marked paid with reference and reason", root.label, shown,
               call(root, method, path.format(pid), json={
                   "transactionRef": "TRX-1", "reason": "DAST settlement", "paidBy": a.id}), None, kind="CONTROL")
        row = rows(f"SELECT status, paid_by::text, paid_at IS NOT NULL, transaction_ref, payment_reason "
                   f"FROM {table} WHERE id = %s", (pid,))
        check(f"T-h{11 + n * 2}", f"Record in {table}",
              row == [("PAID", root.id, True, "TRX-1", "DAST settlement")],
              "paid by the signed-in admin, with time, reference and reason", str(row))


# ─── 3. report ────────────────────────────────────────────────────────────────
def report():
    (OUT / "access-control-report.json").write_text(json.dumps(results, indent=2))
    fails = [r for r in results if r["verdict"] == "FAIL"]
    broken = [r for r in results if r["verdict"] == "CONTROL BROKEN"]
    lines = ["## Policy 2.1 access-control, Policy 2.2 token and Policy 2.4 payment tests (DAST)", "",
             f"Target: {BASE} (local CI environment, throwaway database, mock token issuer)", "",
             f"**{len(fails)} FAIL**, {sum(r['verdict'] == 'PASS' for r in results)} PASS, "
             f"{len(broken)} broken control(s)", "",
             "| ID | Policy test | Stmt | Actor | Request | Expected | Got | Verdict | Note |",
             "|---|---|---|---|---|---|---|---|---|"]
    for r in results:
        lines.append(f"| {r['id']} | {r['policy_test']} | {r['stmt']} | {r['actor']} | `{r['request']}` | "
                     f"{r['expected']} | {r['status']} | **{r['verdict']}** | {r['note']} |")
    md = "\n".join(lines) + "\n"
    (OUT / "access-control-report.md").write_text(md)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a") as f:
            f.write(md)
    print(md)
    if broken:
        print("::error::A control request failed, so the test environment is not valid.")
        return 2
    if fails:
        print(f"::error::{len(fails)} access-control, token or payment test(s) failed: a policy is violated.")
        return 1
    return 0


if __name__ == "__main__":
    for _ in range(60):
        try:
            if requests.get(BASE + "/v3/api-docs", timeout=5).status_code == 200:
                break
        except requests.RequestException:
            pass
        time.sleep(2)
    data = seed()
    # Tokens for the authenticated ZAP API scans (CI workspace only; they expire in 1 hour).
    (OUT / "attendee.token").write_text(data["attendee"].token)
    (OUT / "organizer-a.token").write_text(data["orgA"].token)
    run(data)
    run_token_tests(data)
    run_webhook_tests(data)
    run_refund_payout_tests(data)
    sys.exit(report())
