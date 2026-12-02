import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { FieldPath, Timestamp } from 'firebase-admin/firestore';
import { firstAdminUid } from '../scripts/emulator-fixtures.js';
import { seedEmulator } from '../scripts/seed-emulator.js';
import { localAdminSdk } from '../src/adminSdk.js';

test('checked-in indexes cover all four activity repository query shapes in both directions', async () => {
  const source = await readFile(new URL('../../firestore.indexes.json', import.meta.url), 'utf8');
  const { indexes } = JSON.parse(source);
  for (const fields of [[], ['schoolId'], ['type'], ['schoolId', 'type']]) {
    for (const direction of ['ASCENDING', 'DESCENDING']) {
      const expected = ['status', ...fields].map((fieldPath) => ({ fieldPath, order: 'ASCENDING' }));
      expected.push({ fieldPath: 'startsAt', order: direction });
      assert.ok(indexes.some((index) => index.collectionGroup === 'activities' &&
        index.queryScope === 'COLLECTION' && JSON.stringify(index.fields) === JSON.stringify(expected)),
      `Missing activity index for ${['status', ...fields, 'startsAt'].join(', ')} ${direction}`);
    }
  }
});

test('isolated seeded activity detail and indexed query shapes', async () => {
  const projectId = 'demo-asta-sad-fb05';
  assert.equal(process.env.GCLOUD_PROJECT, projectId, 'Start emulators:exec with the test project.');
  const { db } = localAdminSdk(projectId);
  const activities = db.collection('activities');
  assert.ok((await activities.limit(1).get()).empty, 'Start with fresh emulator data.');
  await seedEmulator({ projectId, bootstrapUid: firstAdminUid, password: randomBytes(16).toString('hex') });

  const ordered = (query, direction = 'asc', size = 25) =>
    query.orderBy('startsAt', direction).orderBy(FieldPath.documentId(), direction).limit(size);
  const published = activities.where('status', '==', 'PUBLISHED');
  const ids = async (query) => (await ordered(query).get()).docs.map((document) => document.id);
  const feed = await ids(published);
  assert.deepEqual(feed, Array.from({ length: 10 }, (_, index) => `fb05-activity-${String(index + 1).padStart(2, '0')}`));
  const detail = await activities.doc(feed[0]).get();
  assert.equal(detail.get('schoolId'), 'fb05-school-01');
  assert.equal(detail.get('type'), 'WORKSHOP');
  assert.equal(detail.get('reservedSeatCount'), 4);
  assert.equal((await activities.doc('fb11-missing').get()).exists, false);

  const reference = Timestamp.fromDate(new Date('2026-12-08T00:00:00Z'));
  assert.deepEqual(await ids(published.where('startsAt', '<', reference)), feed.slice(0, 3));
  assert.deepEqual(await ids(published.where('startsAt', '>=', reference)), feed.slice(3));
  const school = published.where('schoolId', '==', 'fb05-school-01');
  assert.deepEqual(await ids(school), [feed[0], feed[3], feed[6], feed[9]]);
  assert.deepEqual(await ids(published.where('type', '==', 'WORKSHOP')), [feed[0], feed[4], feed[5], feed[9]]);
  const exactDate = detail.get('startsAt');
  const workshop = school.where('type', '==', 'WORKSHOP');
  assert.deepEqual(await ids(workshop.where('startsAt', '>=', exactDate).where('startsAt', '<', reference)), [feed[0]]);
  assert.deepEqual(await ids(workshop.where('startsAt', '<', exactDate)), []);
  assert.deepEqual(await ids(activities.where('status', '==', 'CANCELLED')), []);

  const extra = activities.doc('fb11-activity-tie');
  await extra.create({ ...detail.data(), reservedSeatCount: 0 });
  assert.deepEqual((await ids(published)).slice(0, 2), [feed[0], extra.id]);
  for (const [direction, pair] of [['asc', [feed[0], extra.id]], ['desc', [extra.id, feed[0]]]]) {
    const tieQuery = ordered(workshop.where('startsAt', '==', exactDate), direction, 1);
    const [first] = (await tieQuery.get()).docs;
    const [second] = (await tieQuery.startAfter(first.get('startsAt'), first.id).get()).docs;
    assert.deepEqual([first.id, second.id], pair);
    assert.ok((await tieQuery.startAfter(second.get('startsAt'), second.id).get()).empty);
  }
  await extra.update({ status: 'CANCELLED' });
  const cancelled = activities.where('status', '==', 'CANCELLED')
    .where('schoolId', '==', 'fb05-school-01').where('type', '==', 'WORKSHOP');
  assert.deepEqual(await ids(cancelled), [extra.id]);
  assert.deepEqual(await ids(published), feed);
});
