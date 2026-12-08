import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import {
  collection, deleteDoc, deleteField, doc, getDocFromServer, getDocsFromServer, increment, limit, query,
  runTransaction, serverTimestamp, Timestamp, updateDoc, where, writeBatch,
} from 'firebase/firestore';

const projectId = 'demo-asta-sad-spark08';
const prior = Timestamp.fromMillis(Date.UTC(2026, 11, 1));
const audit = { createdAt: prior, updatedAt: prior };
const path = (db, id) => doc(db, 'answers', id);
const parent = (db, id) => doc(db, 'questions', id);
const marker = (db, id) => doc(db, '_answerChanges', id);
const answer = (questionId, authorId, fields = {}) => ({
  questionId, authorId, body: 'Odgovor', status: 'PUBLISHED', upvoteCount: 0,
  createdAt: serverTimestamp(), updatedAt: serverTimestamp(), ...fields,
});
const witness = (answerId, delta) => ({ answerId, delta, updatedAt: serverTimestamp() });

function stagePublication(batch, db, questionId, answerId, uid, count, fields = {}) {
  batch.set(path(db, answerId), answer(questionId, uid, fields));
  batch.update(parent(db, questionId), { publishedAnswerCount: count + 1, updatedAt: serverTimestamp() });
  batch.set(marker(db, questionId), witness(answerId, 1));
}

function stageRemoval(batch, db, questionId, answerId, count, revision, clearAccepted = false) {
  batch.update(path(db, answerId), { status: 'HIDDEN', previousUpdatedAt: revision, updatedAt: serverTimestamp() });
  batch.update(parent(db, questionId), {
    publishedAnswerCount: count - 1, updatedAt: serverTimestamp(),
    ...(clearAccepted ? { acceptedAnswerId: deleteField() } : {}),
  });
  batch.set(marker(db, questionId), witness(answerId, -1));
}

test('direct answer writes in an isolated Firestore emulator project', async (suite) => {
  assert.equal(process.env.GCLOUD_PROJECT, projectId);
  assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8080');
  const source = process.env.SPARK_CLOUD_ENROLLMENT_RULES === '1'
    ? '../../../firebase/spark-enrollment/firestore.rules' : '../../../firestore.rules';
  const rules = await readFile(new URL(source, import.meta.url), 'utf8');
  const env = await initializeTestEnvironment({ projectId, firestore: { host: '127.0.0.1', port: 8080, rules } });
  suite.after(() => env.cleanup());
  const client = (uid) => env.authenticatedContext(uid).firestore();
  const student = client('student');
  const professor = client('professor');
  const admin = client('admin');
  const highschool = client('highschool');
  const anonymous = env.unauthenticatedContext().firestore();
  const count = async (id) => (await getDocFromServer(parent(highschool, id))).data().publishedAnswerCount;
  const visible = (id) => getDocsFromServer(query(collection(highschool, 'answers'),
    where('questionId', '==', id), where('status', '==', 'PUBLISHED'), limit(26)));
  const publish = (db, uid, q, id = randomUUID()) => runTransaction(db, async (tx) => {
    const question = await tx.get(parent(db, q));
    assert.equal(question.data().status, 'PUBLISHED');
    tx.set(path(db, id), answer(q, uid));
    tx.update(parent(db, q), { publishedAnswerCount: increment(1), updatedAt: serverTimestamp() });
    tx.set(marker(db, q), witness(id, 1));
  }).catch(async (error) => {
    if (error.code !== 'permission-denied') throw error;
    const receipt = await getDocFromServer(path(db, id));
    assert.equal(receipt.data()?.authorId, uid);
    assert.equal(receipt.data()?.questionId, q);
    assert.equal(receipt.data()?.status, 'PUBLISHED');
    assert.equal(receipt.data()?.body, 'Odgovor');
  });

  await env.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    const batch = writeBatch(db);
    batch.set(doc(db, 'schools', 'school'), { name: 'Škola', city: 'Grad', description: 'Opis', ...audit });
    batch.set(doc(db, 'programs', 'program'), { schoolId: 'school', title: 'Program', description: 'Opis', ...audit });
    for (const [uid, role, status = 'ACTIVE'] of [
      ['student', 'STUDENT'], ['professor', 'PROFESSOR'], ['admin', 'ADMIN'], ['highschool', 'HIGHSCHOOL_STUDENT'],
      ['banned', 'STUDENT', 'BANNED'],
    ]) {
      batch.set(doc(db, 'users', uid), {
        displayName: uid, email: uid + '@example.invalid', role, status, ...audit,
        ...(role === 'PROFESSOR' ? { schoolId: 'school', programId: 'program' } : {}),
      });
    }
    for (const id of ['thread', 'race', 'attack', 'separate', 'hidden', 'accepted', 'remove-race']) {
      batch.set(parent(db, id), {
        authorId: 'highschool', title: 'Pitanje', body: 'Sadržaj', tags: [], ...audit,
        status: id === 'hidden' ? 'HIDDEN' : 'PUBLISHED',
        publishedAnswerCount: ['accepted', 'remove-race'].includes(id) ? 1 : 0,
        ...(id === 'accepted' ? { acceptedAnswerId: 'seed-answer' } : {}),
      });
    }
    for (const [id, q] of [['seed-answer', 'accepted'], ['remove-answer', 'remove-race']]) {
      batch.set(path(db, id), answer(q, 'student', { ...audit, upvoteCount: 3 }));
    }
    await batch.commit();
  });

  await suite.test('student and professor can publish, an exact retry is idempotent, and published queries reflect the count', async () => {
    const id = randomUUID();
    await assertSucceeds(publish(student, 'student', 'thread', id));
    await assertSucceeds(publish(student, 'student', 'thread', id));
    await assertSucceeds(publish(professor, 'professor', 'thread'));
    assert.equal(await count('thread'), 2);
    assert.equal((await visible('thread')).size, 2);
    await assertFails(getDocFromServer(doc(professor, 'users', 'student')));
    await assertFails(getDocFromServer(marker(student, 'thread')));
    await assertFails(getDocsFromServer(collection(student, '_answerChanges')));
  });

  await suite.test('concurrent publication and a same-ID race keep counts correct', async () => {
    const submitted = [
      [student, 'student', randomUUID()],
      [professor, 'professor', randomUUID()],
      [student, 'student', randomUUID()],
    ];
    const attempts = [...submitted, submitted[0]];
    const results = await Promise.allSettled(attempts.map(([db, uid, id]) => publish(db, uid, 'race', id)));
    const committed = new Set((await visible('race')).docs.map(answer => answer.id));
    assert.ok(committed.size > 0);
    assert.equal(await count('race'), committed.size);
    for (const [index, result] of results.entries()) {
      if (result.status === 'fulfilled') assert.ok(committed.has(attempts[index][2]));
      else assert.ok(['permission-denied', 'aborted'].includes(result.reason.code));
    }
    // A contended attempt can be denied before the emulator exposes a receipt. Check the
    // committed list before retrying explicitly with the same ID, as for an uncertain outcome.
    for (const [db, uid, id] of submitted) {
      if (!committed.has(id)) await assertSucceeds(publish(db, uid, 'race', id));
    }
    assert.equal(await count('race'), 3);
    assert.deepEqual(new Set((await visible('race')).docs.map(answer => answer.id)),
      new Set(submitted.map(([, , id]) => id)));
  });

  await suite.test('ineligible callers and hidden or missing parents are denied', async () => {
    for (const [db, uid, q] of [
      [admin, 'admin', 'attack'], [highschool, 'highschool', 'attack'], [client('banned'), 'banned', 'attack'],
      [client('missing'), 'missing', 'attack'], [anonymous, 'student', 'attack'],
      [student, 'student', 'hidden'], [student, 'student', 'missing'],
    ]) {
      const batch = writeBatch(db);
      stagePublication(batch, db, q, randomUUID(), uid, 0);
      await assertFails(batch.commit());
    }
    await assertFails(visible('hidden'));
    assert.equal(await count('attack'), 0);
  });

  await suite.test('forged fields, standalone writes, and multiple answers per question in one batch are denied', async () => {
    for (const fields of [
      { authorId: 'professor' }, { body: '\n \u00a0' }, { body: 'x'.repeat(3001) },
      { createdAt: prior }, { status: 'HIDDEN' }, { upvoteCount: 1 }, { previousUpdatedAt: prior },
    ]) {
      const batch = writeBatch(student);
      stagePublication(batch, student, 'attack', randomUUID(), 'student', 0, fields);
      await assertFails(batch.commit());
    }
    for (const skip of ['answer', 'question', 'marker']) {
      const id = randomUUID();
      const batch = writeBatch(student);
      if (skip !== 'answer') batch.set(path(student, id), answer('attack', 'student'));
      if (skip !== 'question') batch.update(parent(student, 'attack'), { publishedAnswerCount: 1, updatedAt: serverTimestamp() });
      if (skip !== 'marker') batch.set(marker(student, 'attack'), witness(id, 1));
      await assertFails(batch.commit());
    }
    for (const delta of [1, 2]) {
      const batch = writeBatch(student);
      stagePublication(batch, student, 'attack', randomUUID(), 'student', delta - 1);
      batch.set(path(student, randomUUID()), answer('attack', 'student'));
      await assertFails(batch.commit());
    }
    const duplicatedMarker = writeBatch(student);
    stagePublication(duplicatedMarker, student, 'attack', randomUUID(), 'student', 0);
    stagePublication(duplicatedMarker, student, 'attack', randomUUID(), 'student', 1);
    await assertFails(duplicatedMarker.commit());
    const wrongParent = writeBatch(student);
    const id = randomUUID();
    stagePublication(wrongParent, student, 'attack', id, 'student', 0, { questionId: 'separate' });
    await assertFails(wrongParent.commit());
    await assertFails(updateDoc(parent(student, 'attack'), { publishedAnswerCount: 99, updatedAt: serverTimestamp() }));
    assert.equal(await count('attack'), 0);
  });

  await suite.test('own edits require exact revision and preserve counts, votes, author, and acceptance', async () => {
    const edit = (db, fields = {}) => updateDoc(path(db, 'seed-answer'), {
      body: 'Izmenjeni odgovor', previousUpdatedAt: prior, updatedAt: serverTimestamp(), ...fields,
    });
    await assertFails(edit(professor));
    await assertFails(edit(student, { upvoteCount: 4 }));
    await assertFails(edit(student, { authorId: 'professor' }));
    await assertFails(edit(student, { createdAt: serverTimestamp() }));
    await assertFails(edit(student, { questionId: 'thread' }));
    await assertFails(edit(student, { updatedAt: prior }));
    await assertSucceeds(edit(student));
    await assertFails(edit(student, { body: 'Zastarela izmena' }));
    const row = (await getDocFromServer(path(student, 'seed-answer'))).data();
    assert.equal(row.body, 'Izmenjeni odgovor');
    assert.equal(row.upvoteCount, 3);
    const question = (await getDocFromServer(parent(student, 'accepted'))).data();
    assert.equal(question.publishedAnswerCount, 1);
    assert.equal(question.acceptedAnswerId, 'seed-answer');
  });

  await suite.test('soft removal clears acceptance and preserves exact history without exposing it to other users', async () => {
    const id = 'seed-answer';
    const date = (await getDocFromServer(path(student, id))).data().updatedAt;
    for (const [db, revision, clear] of [[student, prior, true], [student, date, false], [professor, date, true]]) {
      const batch = writeBatch(db);
      stageRemoval(batch, db, 'accepted', id, 1, revision, clear);
      await assertFails(batch.commit());
    }
    await assertFails(deleteDoc(path(student, id)));
    const good = writeBatch(student);
    stageRemoval(good, student, 'accepted', id, 1, date, true);
    await assertSucceeds(good.commit());
    const duplicate = writeBatch(student);
    stageRemoval(duplicate, student, 'accepted', id, 0, date, true);
    await assertFails(duplicate.commit());
    assert.equal(await count('accepted'), 0);
    assert.equal((await visible('accepted')).size, 0);
    assert.equal((await getDocFromServer(parent(student, 'accepted'))).data().acceptedAnswerId, undefined);
    await assertFails(getDocFromServer(path(professor, id)));
    const history = (await getDocFromServer(path(student, id))).data();
    assert.equal(history.status, 'HIDDEN');
    assert.equal(history.body, 'Izmenjeni odgovor');
    assert.equal(history.authorId, 'student');
    assert.ok(history.createdAt.isEqual(prior));
    assert.ok(history.previousUpdatedAt.isEqual(date));
  });

  await suite.test('parallel removals release one count, and a later answer cannot reuse the old marker', async () => {
    const make = () => {
      const batch = writeBatch(student);
      stageRemoval(batch, student, 'remove-race', 'remove-answer', 1, prior);
      return batch.commit();
    };
    const outcomes = await Promise.allSettled([make(), make()]);
    assert.equal(outcomes.filter((item) => item.status === 'fulfilled').length, 1);
    assert.equal(await count('remove-race'), 0);
    const replay = writeBatch(student);
    replay.set(path(student, randomUUID()), answer('remove-race', 'student'));
    replay.update(parent(student, 'remove-race'), { publishedAnswerCount: 1, updatedAt: serverTimestamp() });
    await assertFails(replay.commit());
  });
});
