<!-- generated-by: gsd-doc-writer -->
# API Reference

Base URL: `http://localhost:8080`

All endpoints require `Authorization: Bearer <accessToken>` unless marked as **public**.

Error responses use [RFC 7807 Problem Detail](https://www.rfc-editor.org/rfc/rfc7807) format. Rate limiting applies to auth endpoints (10 req/min per IP).

---

## Auth

### POST `/api/auth/register` (public)

Register a new user.

**Request:**
```json
{
  "email": "user@example.com",
  "password": "password123"
}
```
- `email` — valid email address (required)
- `password` — minimum 8 characters (required)

**Response (201):**
```json
{
  "accessToken": "eyJ...",
  "refreshToken": "550e8400-..."
}
```

**Errors:** `409` duplicate email, `400` validation failure, `403` `ACCOUNT_BANNED` (the address is on the ban denylist in any spelling; checked after the age and invite checks and before the duplicate check, and nothing is written), `429` rate limited

### POST `/api/auth/login` (public)

**Request:**
```json
{
  "email": "user@example.com",
  "password": "password123"
}
```

**Response (200):** same as register

**Errors:** `401` invalid credentials, `403` `ACCOUNT_SUSPENDED` or `ACCOUNT_BANNED` (only after the password is correct, before the unverified-email check), `429` rate limited

### POST `/api/auth/refresh` (public)

Rotate a refresh token for a new token pair.

**Request:**
```json
{
  "refreshToken": "550e8400-..."
}
```

**Response (200):** same as register

**Errors:** `401` expired/invalid/reused token (reuse revokes all user tokens), `403` `ACCOUNT_SUSPENDED` or `ACCOUNT_BANNED` for a sanctioned account (returned instead of `401` and never treated as token reuse), `429` rate limited

### GET `/api/auth/me`

Returns the current user's ID.

**Response (200):**
```json
{
  "userId": "550e8400-e29b-41d4-a716-446655440000"
}
```

### Account restrictions (403)

An account under an active sanction (a timed suspension or a permanent ban) is refused with `403` and an `application/problem+json` body:

```json
{
  "title": "Forbidden",
  "status": 403,
  "detail": "Account suspended",
  "code": "ACCOUNT_SUSPENDED",
  "reasonCode": "SPAM",
  "suspendedUntil": "2026-12-20T10:00:00Z"
}
```

A ban has the same shape with `code` `ACCOUNT_BANNED` and no `suspendedUntil`:

```json
{
  "title": "Forbidden",
  "status": 403,
  "detail": "Account banned",
  "code": "ACCOUNT_BANNED",
  "reasonCode": "HARASSMENT"
}
```

- `code` is `ACCOUNT_SUSPENDED` or `ACCOUNT_BANNED`.
- `reasonCode` is a coarse category and is one of `HARASSMENT`, `SPAM`, `FAKE_PROFILE`, `INAPPROPRIATE_CONTENT`, `TERMS_VIOLATION` or `OTHER`. It is omitted when none was recorded. No free-text reason is ever returned.
- `suspendedUntil` (ISO-8601 instant) appears only for a suspension. A ban has no end.
- The same body is returned on every authenticated route while the sanction is active, including `GET /api/auth/me` and `DELETE /api/devices/{deviceId}`. There is no read-only exception, and no user logout route exists today, so nothing is exempt (assumption A4). The exemption list is a single named constant in the server, the one place to change if a logout route is added.
- Access tokens are not revoked by a sanction, so the same access token works again when a suspension ends or a sanction is lifted. Refresh tokens issued before the sanction were revoked, so a client holding one must sign in again. Login and refresh answer `403` for a sanctioned account, not `401`.
- Clients should treat `403` with these codes as a terminal account state, not a token problem: do not retry or refresh, show the account state, and (for a suspension) the `suspendedUntil` time.
- Changing an account's email is refused with `403` `ACCOUNT_BANNED`, with the same body as register, when the new address is on the ban denylist in any spelling. `POST /api/auth/change-email` answers it after the current password check and before the taken-address `409`; `POST /api/auth/confirm-email-change` answers it without consuming the token if the address became banned after the link was issued.
- A suspension expires by the clock with no operator action. Sanctions are applied and lifted by operators through the admin API described in `docs/openapi.yaml`, not by any user-facing route; the sanctioned user is notified by email and push when a suspension or ban is applied, and lifting a sanction sends no notice.

---

## User Profile

### POST `/api/profile`

Create a user profile.

**Request:**
```json
{
  "displayName": "Cat Lover",
  "bio": "I love cats!",
  "dateOfBirth": "1995-06-15",
  "gender": "FEMALE",
  "genderPreference": "EVERYONE",
  "ageMin": 18,
  "ageMax": 40,
  "maxDistanceKm": 50
}
```

- `displayName` — max 100 characters (required)
- `bio` — max 1000 characters (optional)
- `gender` — `MALE` or `FEMALE` (required)
- `genderPreference` — `MALE`, `FEMALE`, or `EVERYONE` (required)
- `dateOfBirth` — must be 18+ years ago (required)
- `ageMin` / `ageMax` — 18–99 (required)
- `maxDistanceKm` — ≥1 (required)

**Response (201):** `ProfileResponse`

**Errors:** `409` profile already exists, `400` validation failure

### GET `/api/profile`

Get the current user's profile.

**Response (200):**
```json
{
  "displayName": "Cat Lover",
  "bio": "I love cats!",
  "dateOfBirth": "1995-06-15",
  "gender": "FEMALE",
  "genderPreference": "EVERYONE",
  "ageMin": 18,
  "ageMax": 40,
  "maxDistanceKm": 50,
  "latitude": 51.5074,
  "longitude": -0.1278
}
```

### PUT `/api/profile`

Update profile fields (partial update — only include fields to change).

**Request:**
```json
{
  "displayName": "New Name",
  "bio": "Updated bio"
}
```

**Response (200):** `ProfileResponse`

### PUT `/api/profile/location`

Update the user's geolocation.

**Request:**
```json
{
  "latitude": 51.5074,
  "longitude": -0.1278
}
```

- `latitude` — -90.0 to 90.0 (required)
- `longitude` — -180.0 to 180.0 (required)

**Response (200):** `ProfileResponse`

### GET `/api/profile/completeness`

Check if the profile is complete enough for discovery.

**Response (200):**
```json
{
  "isComplete": false,
  "missingFields": ["location", "photo"]
}
```

---

## User Photos

Photos removed by moderation (see [Moderation notices](#moderation-notices)) never appear in any list, card or profile, to anyone, including their owner. A removal does not renumber the other photos, so `displayOrder` values can have gaps: clients must order by the returned list (already sorted by position), never assume positions are contiguous. The first remaining active photo is the primary one.

### POST `/api/profile/photos/upload-url`

Request a presigned S3 upload URL.

**Request:**
```json
{
  "contentType": "image/jpeg"
}
```

- `contentType` — `image/jpeg` or `image/png` only

**Response (200):**
```json
{
  "photoId": "uuid",
  "uploadUrl": "https://s3...",
  "s3Key": "photos/{userId}/{uuid}.jpg"
}
```

**Errors:** `400` invalid content type, `400` max 6 photos reached

The limit counts active and pending photos only; a photo removed by moderation never counts, so a removal frees one slot.

### POST `/api/profile/photos/{id}/confirm`

Confirm a photo upload. Server verifies the S3 object exists, generates a 200x200 thumbnail and an 800px (long edge) JPEG card rendition at `medium/...`, and activates the photo.

**Response (200):**
```json
{
  "photoId": "uuid",
  "s3Key": "photos/...",
  "thumbnailS3Key": "thumbnails/...",
  "displayOrder": 0,
  "status": "ACTIVE"
}
```

### DELETE `/api/profile/photos/{id}`

Delete a photo. Removes from S3 and renumbers the remaining non-removed photos.

**Response (204)**

**Errors:** `404` unknown photo, a photo of another user, or a photo removed by moderation (a removed photo cannot be deleted by its owner).

### PUT `/api/profile/photos/reorder`

Reorder photos.

**Request:**
```json
{
  "photoIds": ["uuid1", "uuid2", "uuid3"]
}
```

Must include all active photo IDs in the desired order, and only those: a removed photo's id is rejected with `400`.

**Response (200)**

### GET `/api/profile/photos`

List all active photos in display order. Removed photos are not listed.

**Response (200):** array of `PhotoResponse`

---

## Cat Profiles

Cat ownership is optional. Users without cats appear as human cards in the discovery feed.

### POST `/api/cats`

Create a cat profile (max 5 per user).

**Request:**
```json
{
  "name": "Whiskers",
  "age": 3,
  "ageUnit": "YEARS",
  "breed": "Persian",
  "bio": "Fluffy and friendly"
}
```

- `ageUnit` — `MONTHS` or `YEARS`

**Response (201):** `CatProfileResponse`

**Errors:** `409` max 5 cats reached

### GET `/api/cats`

List all cat profiles for the current user.

**Response (200):** array of `CatProfileResponse`

### GET `/api/cats/{catId}`

Get a specific cat profile.

**Response (200):** `CatProfileResponse`

### PUT `/api/cats/{catId}`

Update a cat profile (partial update).

**Response (200):** `CatProfileResponse`

### DELETE `/api/cats/{catId}`

Delete a cat profile. Cascades to all cat photos (S3 objects and DB records).

**Response (204)**

---

## Cat Photos

Photos removed by moderation never appear in any list, card or profile, to anyone, including the cat's owner. A removal does not renumber the other photos, so `displayOrder` values can have gaps: clients order by the returned list. The first remaining active photo is the primary one.

### POST `/api/cats/{catId}/photos/upload-url`

Request a presigned upload URL for a cat photo (max 10 per cat). The limit counts active and pending photos only; a photo removed by moderation never counts.

**Request:**
```json
{
  "contentType": "image/jpeg"
}
```

**Response (200):** `CatUploadUrlResponse`

### POST `/api/cats/{catId}/photos/{photoId}/confirm`

Confirm a cat photo upload.

**Response (200):** `CatConfirmUploadResponse`

### DELETE `/api/cats/{catId}/photos/{photoId}`

Delete a cat photo. Remaining non-removed photos are renumbered.

**Response (204)**

**Errors:** `404` unknown photo, a photo of another cat or user, or a photo removed by moderation (a removed photo cannot be deleted by its owner).

### PUT `/api/cats/{catId}/photos/reorder`

Reorder cat photos.

**Request:**
```json
{
  "photoIds": ["uuid1", "uuid2"]
}
```

Lists active photos only; a removed photo's id is rejected with `400`.

**Response (200)**

### GET `/api/cats/{catId}/photos`

List all active photos for a cat. Removed photos are not listed.

**Response (200):** array of `CatPhotoResponse`

---

## Discovery

### GET `/api/discovery/feed`

Get the mixed discovery feed — **CAT** cards for users with cats, **HUMAN** cards for users without.

**Query params:**
- `cursor` (optional) — base64-encoded pagination cursor
- `pageSize` (optional, default `20`)

**Response (200):**
```json
{
  "cards": [
    {
      "type": "CAT",
      "catId": "uuid",
      "catName": "Whiskers",
      "catAge": 3,
      "catAgeUnit": "YEARS",
      "breed": "Persian",
      "catBio": "Fluffy",
      "userId": "uuid",
      "displayName": "Cat Lover",
      "catPhotoThumbnail": "thumbnails/...",
      "userPhotoThumbnail": "thumbnails/...",
      "catPhotoMedium": "medium/cats/...",
      "userPhotoMedium": "medium/...",
      "distanceKm": 5
    },
    {
      "type": "HUMAN",
      "catId": null,
      "catName": null,
      "userId": "uuid",
      "displayName": "Dog Person",
      "userPhotoThumbnail": "thumbnails/...",
      "catPhotoMedium": null,
      "userPhotoMedium": "medium/...",
      "distanceKm": 3
    }
  ],
  "cursor": {
    "seed": 0.42,
    "offset": 20,
    "hasMore": true
  }
}
```

**Errors:** `400` location required, `400` profile incomplete

**Account restrictions:** a sanctioned user never appears in the feed, in either card type, while the sanction is active.

### GET `/api/discovery/cats/{catId}/owner`

Get the full owner profile for a cat from the feed.

**Response (200):** `OwnerProfileResponse`
```json
{
  "userId": "uuid",
  "displayName": "Cat Lover",
  "bio": "I love cats!",
  "age": 29,
  "gender": "FEMALE",
  "photos": [{"s3Key": "...", "thumbnailS3Key": "..."}],
  "cats": [{"id": "uuid", "name": "Whiskers", "age": 3, "breed": "Persian", "photoThumbnail": "..."}]
}
```

### GET `/api/discovery/users/{userId}/profile`

Get a user's profile from the feed (for human cards).

**Response (200):** `OwnerProfileResponse` (same shape as owner endpoint)

**Account restrictions:** the owner profile, the user profile and the swipe never surface a sanctioned user. Each answers the same `404` as for a user that does not exist, so a client cannot tell a sanctioned user from an absent one.

### POST `/api/discovery/swipe`

Swipe on a cat card or a human card.

**Request (cat card):**
```json
{
  "catId": "uuid",
  "action": "LIKE"
}
```

**Request (human card):**
```json
{
  "targetUserId": "uuid",
  "action": "PASS"
}
```

- Provide `catId` **or** `targetUserId` (not both)
- `action` — `LIKE` or `PASS`

**Response (200):**
```json
{
  "swipeId": "uuid",
  "matched": true,
  "matchId": "uuid"
}
```

`matched` is true when both users have liked each other. `matchId` is present only when a new match is created.

**Errors:** `409` already swiped, `400` cannot swipe on yourself, `404` target not found

---

## Matches

### GET `/api/matches`

List all matches for the current user.

**Account restrictions:** a match with a sanctioned user is omitted from the list, and unmatching that user answers `404`. A suspension keeps the match dormant: it returns unchanged, with its conversation, when the suspension ends. A ban ends the match permanently and lifting the ban does not restore it.

**Response (200):**
```json
{
  "matches": [
    {
      "matchId": "uuid",
      "matchedAt": "2025-06-15T10:30:00Z",
      "otherUser": {
        "userId": "uuid",
        "displayName": "Cat Lover",
        "photoThumbnail": "thumbnails/..."
      },
      "otherUserCats": [
        {"name": "Whiskers", "photoThumbnail": "thumbnails/..."}
      ]
    }
  ]
}
```

---

## Conversations (Chat)

**Account restrictions:** a conversation with a sanctioned user is omitted from the list, and its message history and sending a message answer `404`, the same as a conversation that does not exist. A suspension leaves the conversation intact for when it ends.

### GET `/api/conversations`

List all conversations with unread counts.

**Response (200):**
```json
{
  "conversations": [
    {
      "conversationId": "uuid",
      "matchId": "uuid",
      "otherUser": {"userId": "uuid", "displayName": "Cat Lover", "photoThumbnail": "..."},
      "otherUserCats": [{"name": "Whiskers", "photoThumbnail": "..."}],
      "lastMessage": {"content": "Hey!", "sentAt": "2025-06-15T10:30:00Z", "sentByMe": false},
      "unreadCount": 3
    }
  ]
}
```

### POST `/api/conversations/{id}/read`

Mark a conversation as read.

**Response (204)**

### GET `/api/conversations/{id}/messages`

Get message history for a conversation (cursor-paginated, newest first).

**Query params:**
- `cursor` (optional) — ISO timestamp for pagination
- `size` (optional, default `30`)

**Response (200):**
```json
{
  "messages": [
    {
      "messageId": "uuid",
      "conversationId": "uuid",
      "senderId": "uuid",
      "senderName": "Cat Lover",
      "content": "Hey!",
      "createdAt": "2025-06-15T10:30:00Z"
    }
  ],
  "nextCursor": "2025-06-15T10:29:00Z",
  "hasMore": true
}
```

---

## WebSocket (Chat)

Connect via STOMP over WebSocket at `ws://localhost:8080/ws`.

### Authentication

Pass the JWT as a STOMP `CONNECT` header. The `WebSocketAuthInterceptor` validates the token.

### Account restrictions

When a sanction is applied, every open session of that user is closed with close status `1008` (policy violation) and reason `ACCOUNT_RESTRICTED`. While a user is restricted, `CONNECT`, `SEND` and `SUBSCRIBE` from that user are refused. Message previews and match pushes involving a sanctioned user are not sent, in either direction, and the user's device tokens are kept so notifications resume when the sanction ends.

### Send a Message

**Destination:** `/app/chat.send`

**Payload:**
```json
{
  "conversationId": "uuid",
  "content": "Hello!"
}
```

Or start a new conversation from a match:
```json
{
  "matchId": "uuid",
  "content": "Hello!"
}
```

Either `conversationId` or `matchId` must be provided (not both).

### Subscriptions

- **`/topic/chat/{conversationId}`** — receive messages for a specific conversation
- **`/user/{userId}/queue/notifications`** — receive notifications (new message previews)

### Notification Format

```json
{
  "conversationId": "uuid",
  "messageId": "uuid",
  "senderName": "Cat Lover",
  "preview": "Hey! How are you..."
}
```

---

## Moderation notices

When an operator acts on an account, the user is told about it. There are four notice kinds: a **warning**, a **suspension**, a **ban** and a **photo removal**. Lifting a suspension or a ban sends no notice. There is no endpoint to read notices: they are delivered by email and push only.

**Email.** Every notice is emailed to the account address with a fixed subject per kind. The body states the action taken, the reason label (for example "Inappropriate content"), the reviewer's reason text, the end instant for a suspension, a reference id (the warning, sanction or removed-photo id) to quote when contesting, and the appeal address. It never names or hints at who reported the user.

**Push.** A push is sent to the user's registered devices with `data.type` `moderation_notice` and `data.kind` one of `WARNING`, `SUSPENSION`, `BAN` or `PHOTO_REMOVED`. The title is the email subject. The body states the action and the reason label and names the appeal address; it never contains the reviewer's free text.

```json
{
  "title": "A photo was removed from your Cat Spell profile",
  "body": "A photo was removed from your profile. Reason: Inappropriate content. Details and how to contest were emailed to you; questions: support@example.com.",
  "data": {"type": "moderation_notice", "kind": "PHOTO_REMOVED"}
}
```

**Delivery.** Notices are best effort: they are sent after the action is saved, a failed email or push is logged and not retried, and a delivery failure never undoes the action. Notices are sent even to suspended or banned accounts (device tokens are kept for this reason).

**Appeals.** There is no in-app appeal endpoint; users contest an action by emailing the appeal address named in the notice.

---

## Health & Monitoring

### GET `/actuator/health` (public)

Returns application health status. Component details (S3, WebSocket) visible to authenticated users only.

**Response (200):**
```json
{"status": "UP"}
```

### GET `/actuator/metrics/{name}` (admin token)

Requires an admin access token (`Authorization: Bearer <admin access token>`); anonymous callers, app-user tokens and revoked admin sessions get 401. Returns the Spring Boot metrics body with `name`, `measurements` and `availableTags`, with an optional `?tag=name:value` drill-down; `GET /actuator/metrics` lists the registered meter names.

---

## OpenAPI

Machine-readable API docs are available at `/v3/api-docs` (public). Grouped endpoints:

| Group | Paths |
|-------|-------|
| `auth` | `/api/auth/**` |
| `user` | `/api/profile/**`, `/api/photos/**` |
| `cats` | `/api/cats/**` |
| `discovery` | `/api/discovery/**`, `/api/swipe/**`, `/api/matches/**` |
| `chat` | `/api/chat/**`, `/api/conversations/**` |
