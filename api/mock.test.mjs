import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { createRequire } from 'node:module'
import { once } from 'node:events'
import { createServer } from 'node:net'
import { dirname, resolve } from 'node:path'
import { setTimeout as pause } from 'node:timers/promises'
import { after, before, test } from 'node:test'
import { listGames } from './client.ts'

const require = createRequire(import.meta.url)
const prismPackage = require.resolve('@stoplight/prism-cli/package.json')
const prism = resolve(dirname(prismPackage), require(prismPackage).bin.prism)
const origin = 'http://localhost:5173'
let baseUrl
let server

before(async () => {
  const socket = createServer().listen(0, '127.0.0.1')
  await once(socket, 'listening')
  const { port } = socket.address()
  await new Promise((resolve) => socket.close(resolve))
  baseUrl = `http://127.0.0.1:${port}`
  let logs = ''
  server = spawn(process.execPath, [prism, 'mock', '--errors', '--port', String(port), 'openapi.yaml'])
  for (const stream of [server.stdout, server.stderr]) {
    stream.setEncoding('utf8').on('data', (data) => { logs += data })
  }
  for (let attempt = 0; attempt < 120 && server.exitCode === null; attempt += 1) {
    try {
      await fetch(baseUrl, { signal: AbortSignal.timeout(500) })
      return
    } catch {
      await pause(100)
    }
  }
  assert.fail(`O mock não iniciou.\n${logs}`)
})

after(async () => {
  if (server?.exitCode === null && server.signalCode === null) {
    const stopped = once(server, 'exit')
    server.kill()
    await stopped
  }
})

test('allows web requests from the Vite origin', async () => {
  const page = await listGames(baseUrl, { limit: 1 }, async (url, options) => {
    const headers = new Headers(options.headers)
    headers.set('Origin', origin)
    const response = await fetch(url, { ...options, headers })
    assert.ok([origin, '*'].includes(response.headers.get('access-control-allow-origin')))
    return response
  })
  assert.equal(page.items.length, 1)
  assert.equal(page.nextCursor, null)
})

test('returns the same catalog contract to a native client', async () => {
  const page = await listGames(baseUrl, { limit: 1 })
  assert.equal(page.items[0].name, 'VALORANT')
  assert.equal(page.nextCursor, null)
})

test('returns a documented conflict for an accept command', async () => {
  const response = await fetch(`${baseUrl}/v1/interactions/346da57c-ddca-4ed8-844e-3632de47f125/accept`, {
    method: 'POST',
    headers: { Prefer: 'code=409', Authorization: 'Bearer example-native-session' },
  })
  assert.equal(response.status, 409)
  assert.match(response.headers.get('content-type'), /^application\/problem\+json/)
  const problem = await response.json()
  assert.equal(problem.code, 'SLOT_UNAVAILABLE')
  assert.equal(problem.current.status, 'FULL')
  assert.equal(problem.current.openSlots, 0)
})

test('documents closure when a pending applicant becomes incompatible', async () => {
  const response = await fetch(`${baseUrl}/v1/interactions/346da57c-ddca-4ed8-844e-3632de47f125/accept`, {
    method: 'POST',
    headers: {
      Prefer: 'code=422, example=REQUIREMENTS_CHANGED',
      Authorization: 'Bearer example-native-session',
    },
  })
  assert.equal(response.status, 422, await response.clone().text())
  const problem = await response.json()
  assert.equal(problem.code, 'INCOMPATIBLE_REQUIREMENTS')
  assert.equal(problem.current.status, 'CLOSED')
  assert.equal(problem.current.closeReason, 'REQUIREMENTS_CHANGED')
})

test('documents distinct publication deadlines for spot and recurring flows', async () => {
  const spot = await publicationExample('SPOT_GROUP', 1)
  const recurring = await publicationExample('RECURRING_RECRUITMENT', 2)
  assert.equal(Date.parse(spot.expiresAt) - Date.parse(spot.createdAt), 20 * 60_000)
  assert.equal(Date.parse(recurring.expiresAt) - Date.parse(recurring.createdAt), 7 * 24 * 60 * 60_000)
  assert.equal(spot.positions[0].open, 1)
  assert.equal(recurring.positions[0].open, 2)
})

test('documents availability deadlines for both player flows', async () => {
  for (const [kind, duration] of [
    ['SPOT_PLAYER', 20 * 60_000],
    ['RECURRING_PLAYER', 7 * 24 * 60 * 60_000],
  ]) {
    const result = await matchmakingExample('/v1/availabilities', { kind, gameIds: ['11111111-1111-4111-8111-111111111111'] }, kind)
    const item = result.items[0]
    assert.equal(item.kind, kind)
    assert.equal(Date.parse(item.expiresAt) - Date.parse(item.createdAt), duration)
  }
})

test('documents direct and recurring invitations without reserving a spot', async () => {
  const spot = await matchmakingExample('/v1/invitations', {
    kind: 'SPOT', availabilityId: '66666666-6666-4666-8666-666666666666',
    gameId: '11111111-1111-4111-8111-111111111111',
  }, 'SPOT_DIRECT')
  const recurring = await matchmakingExample('/v1/invitations', {
    kind: 'RECURRING', availabilityId: '66666666-6666-4666-8666-666666666667',
    gameId: '11111111-1111-4111-8111-111111111111',
    publicationId: '44444444-4444-4444-8444-444444444445',
    positionId: '55555555-5555-4555-8555-555555555555',
  }, 'RECURRING_WITH_POSITION')
  assert.equal(spot.status, 'PENDING')
  assert.equal(spot.publicationId, null)
  assert.equal(spot.positionIds.length, 0)
  assert.equal(Date.parse(spot.expiresAt) - Date.parse(spot.createdAt), 30 * 60_000)
  assert.equal(recurring.status, 'PENDING')
  assert.equal(recurring.positionIds.length, 1)
  assert.equal(Date.parse(recurring.expiresAt) - Date.parse(recurring.createdAt), 3 * 24 * 60 * 60_000)
})

test('documents closure of pending invitations after manual availability cancellation', async () => {
  const headers = { Authorization: 'Bearer example-native-session' }
  const availability = await fetch(`${baseUrl}/v1/availabilities/66666666-6666-4666-8666-666666666666`, {
    method: 'DELETE', headers,
  })
  assert.equal(availability.status, 200)
  const item = await availability.json()
  assert.equal(item.status, 'CLOSED')
  assert.equal(item.closeReason, 'PLAYER_CANCELLED')

  const invitation = await fetch(`${baseUrl}/v1/interactions/99999999-9999-4999-8999-999999999999`, {
    headers: { ...headers, Prefer: 'example=AVAILABILITY_CANCELLED' },
  })
  assert.equal(invitation.status, 200)
  const interaction = await invitation.json()
  assert.equal(interaction.availabilityId, item.id)
  assert.equal(interaction.status, 'CLOSED')
  assert.equal(interaction.closeReason, 'AVAILABILITY_CANCELLED')
})

test('documents that automatic availability expiry preserves an invitation until its own deadline', async () => {
  const headers = { Authorization: 'Bearer example-native-session' }
  const availability = await fetch(`${baseUrl}/v1/availabilities/66666666-6666-4666-8666-666666666666`, {
    headers: { ...headers, Prefer: 'example=EXPIRED_WITH_PENDING_INVITATION' },
  })
  assert.equal(availability.status, 200)
  const item = await availability.json()
  assert.equal(item.status, 'EXPIRED')

  const invitation = await fetch(`${baseUrl}/v1/interactions/99999999-9999-4999-8999-999999999999`, {
    headers: { ...headers, Prefer: 'example=PENDING_AFTER_AVAILABILITY_EXPIRED' },
  })
  assert.equal(invitation.status, 200)
  const interaction = await invitation.json()
  assert.equal(interaction.availabilityId, item.id)
  assert.equal(interaction.status, 'PENDING')
  assert.ok(Date.parse(interaction.expiresAt) > Date.parse(item.expiresAt))
})

test('documents a recurring invitation surviving availability expiry for up to three days', async () => {
  const headers = { Authorization: 'Bearer example-native-session' }
  const availability = await fetch(`${baseUrl}/v1/availabilities/66666666-6666-4666-8666-666666666667`, {
    headers: { ...headers, Prefer: 'example=RECURRING_EXPIRED_WITH_PENDING_INVITATION' },
  })
  assert.equal(availability.status, 200)
  const item = await availability.json()
  assert.equal(item.status, 'EXPIRED')

  const invitation = await fetch(`${baseUrl}/v1/interactions/99999999-9999-4999-8999-999999999998`, {
    headers: { ...headers, Prefer: 'example=RECURRING_PENDING_AFTER_AVAILABILITY_EXPIRED' },
  })
  assert.equal(invitation.status, 200)
  const interaction = await invitation.json()
  assert.equal(interaction.kind, 'RECURRING_INVITATION')
  assert.equal(interaction.status, 'PENDING')
  assert.equal(interaction.availabilityId, item.id)
  assert.ok(Date.parse(interaction.createdAt) < Date.parse(item.expiresAt))
  assert.ok(Date.parse(interaction.expiresAt) > Date.parse(item.expiresAt))
  assert.equal(Date.parse(interaction.expiresAt) - Date.parse(interaction.createdAt), 3 * 24 * 60 * 60_000)
})

test('documents a fresh 20 minute window after an eligible departure from a full posting', async () => {
  const response = await fetch(`${baseUrl}/v1/interactions/99999999-9999-4999-8999-999999999997/leave`, {
    method: 'POST',
    headers: { Prefer: 'example=SPOT_REOPENED', Authorization: 'Bearer example-native-session' },
  })
  assert.equal(response.status, 200)
  const result = await response.json()
  assert.equal(result.interaction.closeReason, 'PARTICIPANT_LEFT')
  assert.equal(result.publication.status, 'OPEN')
  assert.equal(result.publication.positions[0].open, 1)
  assert.equal(result.publication.expiresAt, '2026-11-29T20:40:00Z')
})

test('documents no automatic reopening after 30 minutes from acceptance', async () => {
  const response = await fetch(`${baseUrl}/v1/interactions/99999999-9999-4999-8999-999999999997/leave`, {
    method: 'POST',
    headers: {
      Prefer: 'example=SPOT_NOT_REOPENED_AFTER_LIMIT',
      Authorization: 'Bearer example-native-session',
    },
  })
  assert.equal(response.status, 200)
  const result = await response.json()
  assert.ok(Date.parse(result.interaction.closedAt) - Date.parse(result.interaction.acceptedAt) > 30 * 60_000)
  assert.equal(result.publication.status, 'EXPIRED')
  assert.equal(result.publication.positions[0].open, 0)
  assert.equal(result.publication.expiresAt, '2026-11-29T20:20:00Z')
})

test('documents the response when a session has been revoked', async () => {
  await assertProblem('/v1/auth/session', {
    headers: { Authorization: 'Bearer example-revoked-session' },
  }, 401, 'SESSION_REVOKED')
})

test('documents the conflict when a provider identity belongs to another account', async () => {
  await assertProblem('/v1/accounts/me/login-identities/google', {
    method: 'PUT',
    headers: { Authorization: 'Bearer example-native-session' },
    body: { providerProof: 'example-provider-proof', reauthenticationToken: 'example-reauthentication' },
  }, 409, 'IDENTITY_ALREADY_LINKED')
})

test('requires account proof when the Google email is externally managed', async () => {
  await assertProblem('/v1/auth/social/google/login', {
    method: 'POST',
    body: { providerProof: 'example-provider-proof', client: 'MOBILE', rememberMe: true },
  }, 409, 'ACCOUNT_PROOF_REQUIRED')
})

test('documents the forbidden response for a role change without owner permission', async () => {
  await assertProblem('/v1/admin/accounts/346da57c-ddca-4ed8-844e-3632de47f125/roles', {
    method: 'PUT',
    headers: { Cookie: '__Host-buddyup_session=example-staff-session', 'X-CSRF-Token': 'example-csrf-token' },
    body: { roles: ['MODERATION'], reason: 'Atualização da equipe', reauthenticationToken: 'example-reauthentication' },
  }, 403, 'ROLE_FORBIDDEN')
})

test('documents web login without a bearer credential in the response body', async () => {
  const result = await passwordLoginExample({ client: 'WEB' }, 'WEB_SESSION')
  assert.equal(result.session.rememberMe, false)
  assert.ok(result.session.csrfToken)
  assert.ok(!Object.hasOwn(result, 'sessionToken'))
})

test('documents native login with a persistent-session preference', async () => {
  const result = await passwordLoginExample({ client: 'MOBILE', rememberMe: true }, 'REMEMBERED_NATIVE_SESSION')
  assert.equal(result.session.rememberMe, true)
  assert.ok(result.sessionToken)
  assert.ok(!Object.hasOwn(result.session, 'csrfToken'))
})

async function passwordLoginExample(intent, example) {
  const response = await fetch(`${baseUrl}/v1/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Prefer: `example=${example}` },
    body: JSON.stringify({ email: 'player@example.com', password: 'example-password', ...intent }),
  })

  assert.equal(response.status, 200)
  return response.json()
}

async function publicationExample(kind, quantity) {
  return matchmakingExample('/v1/publications', {
    kind,
    gameId: '11111111-1111-4111-8111-111111111111',
    modeId: '22222222-2222-4222-8222-222222222222',
    positions: [{ roleId: '33333333-3333-4333-8333-333333333333', quantity }],
  }, kind)
}

async function matchmakingExample(path, body, example) {
  const response = await fetch(`${baseUrl}${path}`, {
    method: 'POST',
    headers: {
      Authorization: 'Bearer example-native-session',
      'Content-Type': 'application/json',
      Prefer: `example=${example}`,
    },
    body: JSON.stringify(body),
  })
  assert.equal(response.status, 201)
  return response.json()
}

async function assertProblem(path, request, status, code) {
  const response = await fetch(`${baseUrl}${path}`, {
    ...request,
    headers: {
      ...request.headers,
      Prefer: `code=${status}, example=${code}`,
      ...(request.body && { 'Content-Type': 'application/json' }),
    },
    body: request.body && JSON.stringify(request.body),
  })

  assert.equal(response.status, status)
  assert.match(response.headers.get('content-type'), /^application\/problem\+json/)
  assert.equal((await response.json()).code, code)
}
