import assert from 'node:assert/strict';
import test from 'node:test';
import { FieldValue, Timestamp } from 'firebase-admin/firestore';
import { mutateAnswer } from '../src/answers.js';
import * as callables from '../src/index.js';

const original = new Timestamp(1000, 0);
const audit = { createdAt: original, updatedAt: original };
const wire = ({ seconds, nanoseconds }) => ({ seconds, nanoseconds });
const first = 'b4050000-0000-4000-8000-000000000001';
const second = 'b4050000-0000-4000-8000-000000000002';
const parent = 'questions/question-one';
const answerPath = (id) => `answers/${id}`;
const profile = (role, extra = {}) => ({
  displayName: 'Local fixture', email: 'demo@example.invalid', status: 'ACTIVE', role, ...audit, ...extra,
});
const publish = (id = first, extra = {}) => ({ answerId: id, questionId: 'question-one', body: '  Tekst odgovora.  ', ...extra });

function fixture() {
  const data = new Map([
    ['users/student', profile('STUDENT')], ['users/other', profile('STUDENT')],
    ['users/admin', profile('ADMIN')], ['users/highschool', profile('HIGHSCHOOL_STUDENT')],
    ['users/professor', profile('PROFESSOR', { schoolId: 'school-one' })],
    ['users/banned', profile('STUDENT', { status: 'BANNED' })], ['schools/school-one', {}],
    [parent, { status: 'PUBLISHED', publishedAnswerCount: 0, ...audit }],
  ]);
  let version = 0;
  const db = {
    collection: (collection) => ({ doc: (id) => `${collection}/${id}` }),
    async runTransaction(operation) {
      for (let attempt = 0; attempt < 8; attempt++) {
        const before = version;
        const patches = [];
        const result = await operation({
          get: async (path) => {
            assert.equal(patches.length, 0);
            return { exists: data.has(path), data: () => data.get(path) };
          },
          create: (path, fields) => patches.push({ path, fields, create: true }),
          update: (path, fields) => patches.push({ path, fields, create: false }),
        });
        if (before !== version) continue;
        if (!patches.length) return result;
        const commit = new Timestamp(1000 + ++version, 0);
        for (const { path, fields, create } of patches) {
          assert.equal(data.has(path), !create);
          const stored = { ...data.get(path) };
          for (const [key, value] of Object.entries(fields)) {
            if (value?.isEqual?.(FieldValue.delete())) delete stored[key];
            else stored[key] = value?.isEqual?.(FieldValue.serverTimestamp()) ? commit : value;
          }
          data.set(path, stored);
        }
        return result;
      }
      throw new Error('Transaction test retry limit exceeded.');
    },
  };
  return {
    mutate: (uid, action, body) => mutateAnswer(db, uid, action, body),
    get: (path) => data.get(path),
    replace: (path, value) => { data.set(path, value); version++; },
  };
}

test('eligible roles can publish concurrently and retries of the same UUID increment once', async () => {
  const store = fixture();
  await Promise.all([
    store.mutate('student', 'publish', publish()), store.mutate('student', 'publish', publish()),
    store.mutate('professor', 'publish', publish(second)),
  ]);
  assert.equal(store.get(parent).publishedAnswerCount, 2);
  const answer = store.get(answerPath(first));
  assert.deepEqual(
    { ...answer, createdAt: null, updatedAt: null },
    { questionId: 'question-one', authorId: 'student', body: 'Tekst odgovora.', status: 'PUBLISHED',
      upvoteCount: 0, createdAt: null, updatedAt: null },
  );
  assert.ok(answer.createdAt.isEqual(answer.updatedAt));
  await assert.rejects(store.mutate('student', 'publish', publish(first, { body: 'new' })), { code: 'already-exists' });
  await assert.rejects(store.mutate('other', 'publish', publish()), { code: 'permission-denied' });
  assert.equal(store.get(parent).publishedAnswerCount, 2);
});

test('denies unauthorized authors and rejects forged fields, invalid input and missing/hidden parents', async () => {
  const store = fixture();
  for (const uid of ['admin', 'highschool', 'banned', 'missing']) {
    await assert.rejects(store.mutate(uid, 'publish', publish()), { code: 'permission-denied' });
  }
  await assert.rejects(store.mutate(undefined, 'publish', publish()), { code: 'unauthenticated' });
  for (const fields of [{ authorId: 'professor' }, { upvoteCount: 9 }, { body: '  ' }, { body: 'a'.repeat(3001) }]) {
    await assert.rejects(store.mutate('student', 'publish', publish(first, fields)), { code: 'invalid-argument' });
  }
  await assert.rejects(store.mutate('student', 'publish', publish(first, { questionId: 'missing' })), { code: 'not-found' });
  store.replace(parent, { ...store.get(parent), status: 'HIDDEN' });
  await assert.rejects(store.mutate('student', 'publish', publish()), { code: 'not-found' });
  assert.equal(store.get(parent).publishedAnswerCount, 0);
  assert.equal(store.get(answerPath(first)), undefined);
});

test('owner edits and removes by revision, preserving audit history and clearing acceptance once', async () => {
  const store = fixture();
  await store.mutate('student', 'publish', publish());
  const created = store.get(answerPath(first));
  store.replace(parent, { ...store.get(parent), acceptedAnswerId: first });
  const originalParent = store.get(parent);
  const edit = { answerId: first, body: 'Izmenjen tekst.', revision: wire(created.updatedAt) };
  await assert.rejects(store.mutate('other', 'edit', edit), { code: 'permission-denied' });
  await assert.rejects(store.mutate('admin', 'remove', { answerId: first, revision: edit.revision }),
    { code: 'permission-denied' });
  await store.mutate('student', 'edit', edit);
  await store.mutate('student', 'edit', edit); // Same body and revision when the earlier response was lost.
  const edited = store.get(answerPath(first));
  assert.equal(edited.body, edit.body);
  assert.ok(edited.createdAt.isEqual(created.createdAt));
  assert.equal(edited.upvoteCount, 0);
  assert.equal(store.get(parent), originalParent);
  await assert.rejects(store.mutate('student', 'remove', { answerId: first, revision: edit.revision }),
    { code: 'failed-precondition', details: 'ANSWER_CONFLICT' });
  const removal = { answerId: first, revision: wire(edited.updatedAt) };
  await assert.rejects(store.mutate('other', 'remove', removal), { code: 'permission-denied' });
  await Promise.all([store.mutate('student', 'remove', removal), store.mutate('student', 'remove', removal)]);
  assert.equal(store.get(parent).publishedAnswerCount, 0);
  assert.equal(store.get(parent).acceptedAnswerId, undefined);
  assert.equal(store.get(answerPath(first)).status, 'HIDDEN');
  assert.equal(store.get(answerPath(first)).authorId, 'student');
});

test('bad counts fail closed and an answer cannot decrement a zero count', async () => {
  const store = fixture();
  store.replace(parent, { status: 'PUBLISHED', publishedAnswerCount: -1 });
  await assert.rejects(store.mutate('student', 'publish', publish()), { details: 'INVALID_DATA' });
  store.replace(parent, { status: 'PUBLISHED', publishedAnswerCount: 0 });
  store.replace(answerPath(first), {
    authorId: 'student', questionId: 'question-one', status: 'PUBLISHED', body: 'Tekst.', upvoteCount: 0, ...audit,
  });
  await assert.rejects(store.mutate('student', 'remove', { answerId: first, revision: wire(original) }),
    { details: 'INVALID_DATA' });
  assert.equal(store.get(answerPath(first)).status, 'PUBLISHED');
});

test('every callable rejects execution outside the Functions emulator', async () => {
  const previous = process.env.FUNCTIONS_EMULATOR;
  process.env.FUNCTIONS_EMULATOR = 'false';
  try {
    assert.equal(Object.keys(callables).length, 19);
    for (const callable of Object.values(callables)) {
      await assert.rejects(() => callable.run({ auth: { uid: 'fixture' }, data: {} }), {
        code: 'failed-precondition',
      });
    }
  } finally {
    if (previous === undefined) delete process.env.FUNCTIONS_EMULATOR;
    else process.env.FUNCTIONS_EMULATOR = previous;
  }
});
