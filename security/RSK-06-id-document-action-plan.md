# RSK-06 — ID-Document Protection: Action Plan

**Risk:** RSK-06 (Information Disclosure) · **Owner:** Member 6 — Bandara C.B.R.N.D. (225013E)
**Control item:** "Protected documents — ID cards stored as Cloudinary `authenticated` assets,
served through signed URLs valid for 5 minutes to the reviewing tenant admin only, and deleted
30 days after verification."

## Status
Three of the four RSK-06 controls are implemented in this branch (secure logging, safe errors,
guest-list data minimisation). The **protected-documents** control is split out here because it is
**not contained to one module** and cannot be verified without a live Cloudinary account, so
shipping it half-wired would break ID-card display. The reusable backend capability is in place;
the wiring below is the remaining action plan.

## Capability already delivered
`CloudinaryService` (this branch):
- `uploadAuthenticatedDocument(file)` — uploads as a Cloudinary `authenticated` asset, returns the
  **public ID** (not a public URL).
- `generateSignedAuthenticatedUrl(publicId)` — builds a signature-protected delivery URL; the bare
  URL returns HTTP 401 without the signature. Covered by `CloudinaryServiceSignedUrlTest`.

## Why it is not yet wired (blast radius)
1. **Two upload paths.** `AttendeeOnboarding.tsx` uploads the ID card server-side
   (`RegistrationCommandService` → `cloudinaryService.uploadDocument`). `SignUpPage.tsx` uploads the
   ID card **client-side directly to Cloudinary** and sends only the URL string to the backend.
2. **`idCardUrl` is returned to clients** in `RegistrationResponse`, `AttendeeProfileDto` and
   `UserRegistrationDto` (via `IdentityMapper`, `UserService`) — switching storage from a public URL
   to an authenticated public ID requires every read site to mint a signed URL instead.
3. **No TTL primitive.** True 5-minute expiry needs Cloudinary **auth tokens** (an account feature),
   not just a signed delivery URL.

## Action plan
1. **Storage:** add `idCardPublicId` + `idCardVerifiedAt` to `AttendeeProfile` (migration
   `V4__id_document_retention.sql`); keep `idCardUrl` only transiently.
2. **Server upload path:** switch `RegistrationCommandService.completeProfile` to
   `uploadAuthenticatedDocument`, storing the public ID.
3. **Client upload path:** move the `SignUpPage.tsx` ID-card upload to a backend endpoint so it also
   lands as an authenticated asset (the browser cannot sign authenticated uploads safely).
4. **Serve:** stop returning `idCardUrl` in general DTOs. Add a tenant-admin-only endpoint
   `GET /api/v1/tenantadmin/attendees/{id}/id-card` that returns a freshly signed URL
   (`generateSignedAuthenticatedUrl`, upgraded to an auth-token URL with a 5-minute TTL), guarded so
   only the reviewing tenant admin of that user's tenant can call it.
5. **Retention:** a `@Scheduled` job deletes authenticated ID assets 30 days after
   `idCardVerifiedAt` (Cloudinary `destroy` with `type=authenticated`).

## Verification (when wired)
- An ID-card public ID with no signature returns 401 from Cloudinary.
- A non-reviewing user calling the id-card endpoint gets 403.
- A signed URL older than its TTL is rejected.
- 30 days after verification the asset no longer exists.
