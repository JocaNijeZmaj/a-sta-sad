import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import test from 'node:test';
import { localAdminSdk } from '../src/adminSdk.js';
import { bootstrapMarkerPath, privilegedAccounts } from '../src/privilegedAccounts.js';
import { firstAdminUid, fixtures, seedMarkerPath } from '../scripts/emulator-fixtures.js';
import { seedEmulator, verifyEmulator } from '../scripts/seed-emulator.js';

const projectId = 'demo-asta-sad-fb05';
const options = { projectId, bootstrapUid: firstAdminUid, password: randomBytes(16).toString('hex') };
const expectedCounts = { schools: 3, programs: 6, activities: 10, enrollments: 45, questions: 5, answers: 10, answerVotes: 5 };
const canonicalId = (...parts) => ['v1', ...parts.map((part) => Buffer.from(part).toString('base64url'))].join('.');

test('deterministic fixtures satisfy schema relationships, dates, counts, and canonical IDs', () => {
  const data = fixtures();
  assert.deepEqual(fixtures(), data);
  const rows = [...data.catalog, ...data.content];
  const users = new Map(data.users.map((user) => [user.uid, user]));
  const docs = new Map(rows.map(({ path, fields }) => [path, fields]));
  const collection = (name) => rows.filter(({ path }) => path.startsWith(`${name}/`));
  assert.equal(users.size, data.users.length);
  assert.equal(new Set(data.users.map(({ email }) => email)).size, users.size);
  assert.equal(docs.size, rows.length);
  for (const [role, count] of Object.entries({ ADMIN: 2, PROFESSOR: 5, STUDENT: 30, HIGHSCHOOL_STUDENT: 3 })) {
    assert.equal(data.users.filter((user) => user.role === role).length, count);
  }
  for (const [name, count] of Object.entries(expectedCounts)) assert.equal(collection(name).length, count);
  for (const user of data.users) {
    assert.match(user.email, /@example\.invalid$/);
    if (user.schoolId) assert.ok(docs.has(`schools/${user.schoolId}`));
  }
  for (const { fields } of collection('programs')) assert.ok(docs.has(`schools/${fields.schoolId}`));
  const enrollments = collection('enrollments');
  const activities = collection('activities');
  const reference = Date.UTC(2026, 11, 8);
  assert.ok(activities.some(({ fields }) => fields.endsAt.toMillis() < reference));
  assert.ok(activities.some(({ fields }) => fields.startsAt.toMillis() > reference));
  assert.ok(activities.some(({ fields }) => fields.capacity === fields.reservedSeatCount));
  assert.ok(activities.some(({ fields }) => fields.reservedSeatCount === 0));
  for (const { path, fields } of activities) {
    assert.ok(docs.has(`schools/${fields.schoolId}`));
    assert.equal(users.get(fields.authorId).role, 'PROFESSOR');
    assert.equal(users.get(fields.authorId).schoolId, fields.schoolId);
    assert.ok(fields.startsAt.toMillis() < fields.endsAt.toMillis());
    const reserved = enrollments.filter(({ fields }) => `activities/${fields.activityId}` === path &&
      ['ACTIVE', 'COMPLETED'].includes(fields.status));
    assert.equal(fields.reservedSeatCount, reserved.length);
    assert.ok(reserved.length <= fields.capacity);
  }
  assert.ok(enrollments.some(({ fields }) => fields.status === 'ACTIVE' &&
    users.get(fields.studentId).role === 'HIGHSCHOOL_STUDENT'));
  for (const { path, fields } of enrollments) {
    const activity = docs.get(`activities/${fields.activityId}`);
    assert.ok(['STUDENT', 'HIGHSCHOOL_STUDENT'].includes(users.get(fields.studentId).role));
    assert.equal(path, `enrollments/${canonicalId(fields.activityId, fields.studentId)}`);
    assert.ok(fields.createdAt.toMillis() < activity.startsAt.toMillis());
    if (fields.status === 'COMPLETED') {
      assert.ok(fields.completionNote);
      assert.ok(fields.updatedAt.toMillis() >= activity.endsAt.toMillis());
    } else if (fields.status === 'CANCELLED') {
      assert.ok(fields.cancellationReason);
    }
  }
  const answers = collection('answers');
  const votes = collection('answerVotes');
  for (const { path, fields } of collection('questions')) {
    assert.equal(users.get(fields.authorId).role, 'HIGHSCHOOL_STUDENT');
    assert.ok(docs.has(`schools/${fields.schoolId}`));
    const accepted = docs.get(`answers/${fields.acceptedAnswerId}`);
    assert.equal(`questions/${accepted.questionId}`, path);
    assert.equal(accepted.status, 'PUBLISHED');
    assert.equal(fields.publishedAnswerCount, answers.filter(({ fields }) =>
      `questions/${fields.questionId}` === path && fields.status === 'PUBLISHED').length);
  }
  for (const { path, fields } of answers) {
    assert.ok(docs.has(`questions/${fields.questionId}`));
    assert.ok(['STUDENT', 'PROFESSOR'].includes(users.get(fields.authorId).role));
    assert.equal(fields.upvoteCount, votes.filter(({ fields }) => `answers/${fields.answerId}` === path).length);
  }
  for (const { path, fields } of votes) {
    assert.ok(users.has(fields.userId));
    assert.ok(docs.has(`answers/${fields.answerId}`));
    assert.equal(path, `answerVotes/${canonicalId(fields.answerId, fields.userId)}`);
    assert.equal(fields.value, 1);
  }
});

test('seed and verifier reject unsafe emulator configuration and missing input', async () => {
  const saved = { ...process.env };
  try {
    delete process.env.FIREBASE_AUTH_EMULATOR_HOST;
    await assert.rejects(seedEmulator(options), /loopback/);
    process.env.FIREBASE_AUTH_EMULATOR_HOST = '192.0.2.1:9099';
    await assert.rejects(verifyEmulator(options), /loopback/);
    process.env.FIREBASE_AUTH_EMULATOR_HOST = '127.0.0.1:9099';
    delete process.env.FIRESTORE_EMULATOR_HOST;
    await assert.rejects(seedEmulator(options), /loopback/);
    process.env.FIRESTORE_EMULATOR_HOST = '127.0.0.1:8080';
    process.env.GCLOUD_PROJECT = 'wrong-project-id';
    await assert.rejects(seedEmulator(options), /must match/);
    process.env.GCLOUD_PROJECT = projectId;
    process.env.GOOGLE_CLOUD_PROJECT = projectId;
    await assert.rejects(seedEmulator({ ...options, projectId: 'unrelated-project' }), /project ID/);
    await assert.rejects(seedEmulator({ ...options, password: undefined }), /FB05_EMULATOR_PASSWORD/);
    await assert.rejects(seedEmulator({ ...options, bootstrapUid: undefined }), /Explicitly select/);
  } finally {
    for (const key of ['FIREBASE_AUTH_EMULATOR_HOST', 'FIRESTORE_EMULATOR_HOST', 'GCLOUD_PROJECT', 'GOOGLE_CLOUD_PROJECT']) {
      if (saved[key] === undefined) delete process.env[key];
      else process.env[key] = saved[key];
    }
  }
});

test('isolated seed preserves unrelated data, signs in all users, and is repeatable', async () => {
  assert.equal(process.env.GCLOUD_PROJECT, projectId, 'Run this suite with emulators:exec and the FB-05 test project.');
  const { auth, db } = localAdminSdk(projectId);
  const existing = await auth.createUser({ uid: 'developer-auth', email: 'developer@example.invalid' });
  const school = db.doc('schools/developer-school');
  await school.create({ name: 'Developer fixture' });
  const collision = db.doc('schools/fb05-school-01');
  await collision.create({ name: 'Developer collision' });
  await assert.rejects(seedEmulator(options), /occupies the FB-05 namespace/);
  assert.equal((await collision.get()).get('name'), 'Developer collision');
  assert.equal((await db.doc(seedMarkerPath).get()).exists, false);
  await collision.delete();

  const authCollision = await auth.createUser({ uid: 'other-uid', email: 'fb05-admin-01@example.invalid' });
  await assert.rejects(seedEmulator(options), /unclaimed FB-05 namespace/);
  assert.equal((await auth.getUserByEmail(authCollision.email)).uid, authCollision.uid);
  await auth.deleteUser(authCollision.uid);

  const marker = db.doc(bootstrapMarkerPath);
  await marker.create({ uid: existing.uid });
  await assert.rejects(seedEmulator(options), /different bootstrap administrator/);
  assert.equal((await marker.get()).get('uid'), existing.uid);
  await marker.delete();

  const result = await seedEmulator(options);
  assert.deepEqual(result, { users: 40, documents: 84 });
  const bootstrap = (await marker.get()).data();
  const activity = db.doc('activities/fb05-activity-01');
  const before = (await activity.get()).updateTime;
  const accountBefore = (await auth.getUser('fb05-admin-02')).metadata.creationTime;
  await assert.rejects(privilegedAccounts({ auth, db }).bootstrapAdmin(firstAdminUid), /already completed/);
  assert.deepEqual(await seedEmulator(options), result);
  assert.deepEqual(await verifyEmulator(options), result);
  assert.deepEqual((await marker.get()).data(), bootstrap);
  assert.deepEqual((await activity.get()).updateTime, before);
  assert.equal((await auth.getUser('fb05-admin-02')).metadata.creationTime, accountBefore);
  assert.equal((await auth.listUsers()).users.length, 41);
  assert.equal((await db.collection('users').count().get()).data().count, 40);
  for (const [name, count] of Object.entries(expectedCounts)) {
    assert.equal((await db.collection(name).count().get()).data().count, count + (name === 'schools' ? 1 : 0));
  }
  assert.equal((await auth.getUser(existing.uid)).email, existing.email);
  assert.equal((await school.get()).get('name'), 'Developer fixture');
  await activity.update({ title: 'Edited by developer' });
  await assert.rejects(seedEmulator(options), /differs from the fixture/);
  assert.equal((await activity.get()).get('title'), 'Edited by developer');
});
