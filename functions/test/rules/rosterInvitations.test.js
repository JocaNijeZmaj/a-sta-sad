import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import { collection, doc, getDocFromServer, getDocsFromServer, limit, query, runTransaction, serverTimestamp, Timestamp, writeBatch } from 'firebase/firestore';
import { pairId } from '../../src/pairId.js';

const projectId = 'demo-asta-sad-spark07b';
const future = Timestamp.fromMillis(Date.now() + 3600000);
const old = Timestamp.fromMillis(Date.now() - 3600000);
const explicitTerms = Array.from({ length: 24 }, (_, index) => ({
  id: 'term-' + index,
  startsAt: Timestamp.fromMillis(future.toMillis() + index * 150_000),
  endsAt: Timestamp.fromMillis(future.toMillis() + (index + 1) * 150_000),
}));
const audit = { createdAt: old, updatedAt: old };
const token = (i) => i.toString(16).padStart(32, '0');
const invite = (db, code) => doc(db, 'rosterInvitations', code);
const event = (db, id) => doc(db, 'activities', id);
const row = (db, id, uid) => doc(db, 'enrollments', pairId(id, uid));
const marker = (db, id) => doc(db, '_rosterAdditions', id);
const offer = (id, uid) => ({
  activityId: id, participantUid: uid, participantDisplayName: uid, createdAt: serverTimestamp(),
  expiresAt: Timestamp.fromMillis(Date.now() + 570000), redeemedAt: null,
});

function writes(tx, db, manager, code, id, uid, count, prior, skip = '') {
  const timestamp = serverTimestamp();
  if (skip !== 'row') tx.set(row(db, id, uid), {
    activityId: id, studentId: uid, participantDisplayName: uid,
    status: 'ACTIVE', createdAt: prior ?? timestamp, updatedAt: timestamp,
  });
  if (skip !== 'seat') tx.update(event(db, id), { reservedSeatCount: count, updatedAt: timestamp });
  if (skip !== 'token') tx.update(invite(db, code), { redeemedAt: timestamp, redeemedBy: manager });
  if (skip !== 'marker') tx.set(marker(db, id), { code, enrollmentId: pairId(id, uid), updatedAt: timestamp });
}

function redeem(db, manager, code, expectedActivity, afterRead) {
  let first = true;
  return runTransaction(db, async tx => {
    await tx.get(doc(db, 'users', manager));
    const pass = (await tx.get(invite(db, code))).data();
    if (!pass || pass.redeemedAt || pass.activityId !== expectedActivity) throw new Error('INVALID_CODE');
    const item = (await tx.get(event(db, expectedActivity))).data();
    let previous;
    try { previous = (await tx.get(row(db, expectedActivity, pass.participantUid))).data(); }
    catch (error) { if (error.code !== 'permission-denied') throw error; }
    if (previous && previous.status !== 'CANCELLED') throw new Error('CLOSED');
    if (first && afterRead) { first = false; await afterRead(); }
    if (item.reservedSeatCount >= item.capacity) throw new Error('FULL');
    writes(tx, db, manager, code, expectedActivity, pass.participantUid, item.reservedSeatCount + 1, previous?.createdAt);
  });
}

test('SPARK-07B consent-based roster addition', { timeout: 120000 }, async suite => {
  assert.equal(process.env.GCLOUD_PROJECT, projectId);
  assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8080');
  const file = process.env.SPARK_CLOUD_ENROLLMENT_RULES === '1' ?
    '../../../firebase/spark-enrollment/firestore.rules' : '../../../firestore.rules';
  const rules = await readFile(new URL(file, import.meta.url), 'utf8');
  const env = await initializeTestEnvironment({ projectId, firestore: { host: '127.0.0.1', port: 8080, rules } });
  suite.after(() => env.cleanup());
  const client = uid => env.authenticatedContext(uid, { role: 'ADMIN' }).firestore();
  const admin = client('admin'), prof = client('prof'), student = client('student'), pupil = client('pupil');
  const inspect = run => env.withSecurityRulesDisabled(context => run(context.firestore()));
  await inspect(async db => {
    const batch = writeBatch(db);
    batch.set(doc(db,'schools','a'), { name: 'A' });
    batch.set(doc(db,'schools','b'), { name: 'B' });
    batch.set(doc(db,'programs','p'), { schoolId: 'a' });
    for (const [uid, role, extra] of [
      ['admin','ADMIN',{}], ['prof','PROFESSOR',{ schoolId:'a',programId:'p' }],
      ['cross','PROFESSOR',{ schoolId:'b' }], ['blocked','PROFESSOR',{ schoolId:'a',status:'BANNED' }],
      ['student','STUDENT',{ programId:'p' }], ['pupil','HIGHSCHOOL_STUDENT',{ schoolId:'a' }],
      ['banned','STUDENT',{status:'BANNED'}],
    ]) batch.set(doc(db,'users',uid), { role, status:'ACTIVE', displayName:uid, email:uid+'@example.invalid', ...audit, ...extra });
    for (const id of ['valid','rejoin','race','last','tamper','self-race','remove-race']) batch.set(event(db,id), {
      schoolId:id === 'rejoin' ? 'b':'a', authorId:'admin',title:'Radionica',description:'Opis',location:'Sala',
      startsAt:future,endsAt:Timestamp.fromMillis(future.toMillis()+3600000),capacity:id === 'remove-race' ? 2 : 1,
      reservedSeatCount:id === 'remove-race' ? 1 : 0,cost:0,type:'WORKSHOP',status:'PUBLISHED',...audit,
      ...(id === 'valid' ? { timeSlots: explicitTerms } : {}),
    });
    batch.set(row(db,'rejoin','pupil'), {
      activityId:'rejoin',studentId:'pupil',status:'CANCELLED',cancellationReason:'Ranije otkazano',...audit,
    });
    batch.set(row(db,'remove-race','student'), {
      activityId:'remove-race',studentId:'student',status:'ACTIVE',...audit,
    });
    batch.set(invite(db,token(15)), { ...offer('tamper','student'), createdAt:old, expiresAt:old });
    batch.set(invite(db,token(16)), { ...offer('tamper','banned'), createdAt:old });
    await batch.commit();
  });

  const issue = (db, code, data) => writeBatch(db).set(invite(db,code), data).commit();

  await suite.test('scoped managers redeem consent, preserve history, and cannot enumerate', async () => {
    await assertSucceeds(issue(student, token(1), offer('valid','student')));
    await assertSucceeds(issue(pupil, token(2), offer('rejoin','pupil')));
    await assertFails(getDocsFromServer(query(collection(prof,'rosterInvitations'), limit(1))));
    await assertFails(getDocFromServer(doc(prof,'users','student')));
    for (const db of [client('cross'),client('blocked'),client('missing'),student,pupil,env.unauthenticatedContext().firestore()]) {
      await assertFails(getDocFromServer(invite(db,token(1))));
    }
    await assert.rejects(redeem(prof,'prof',token(1),'tamper'), /INVALID_CODE/);
    await assertSucceeds(redeem(prof,'prof',token(1),'valid'));
    await assertSucceeds(redeem(admin,'admin',token(2),'rejoin'));
    await assert.rejects(redeem(prof,'prof',token(1),'valid'), /INVALID_CODE/);
    await assertFails(getDocFromServer(invite(admin,token(1))));
    assert.equal((await getDocFromServer(row(student,'valid','student'))).get('participantDisplayName'), 'student');
    const rejoined = await getDocFromServer(row(pupil,'rejoin','pupil'));
    assert.ok(rejoined.get('createdAt').isEqual(old));
    assert.equal(rejoined.get('cancellationReason'), undefined);
    const activity = await getDocFromServer(event(prof,'valid'));
    assert.equal(activity.get('reservedSeatCount'), 1);
    assert.deepEqual(activity.get('timeSlots'), explicitTerms);
    const original = await getDocFromServer(row(student,'valid','student'));
    const cancelledAt = serverTimestamp();
    await assertSucceeds(writeBatch(student)
      .update(original.ref, {
        status: 'CANCELLED', cancellationReason: 'Promena plana',
        cancelledFromUpdatedAt: original.get('updatedAt'), updatedAt: cancelledAt,
      })
      .update(event(student,'valid'), { reservedSeatCount: 0, updatedAt: cancelledAt }).commit());
    const replay = writeBatch(prof);
    writes(replay,prof,'prof',token(1),'valid','student',1,original.get('createdAt'));
    await assertFails(replay.commit());
  });

  await suite.test('forged ownership, oversize expiry, absent, expired and banned invitations fail closed', async () => {
    await assertFails(issue(student,token(3),offer('tamper','pupil')));
    await assertFails(issue(student,token(4),{ ...offer('tamper','student'), participantDisplayName:'Spoof' }));
    await assertFails(issue(student,token(5),{ ...offer('tamper','student'), expiresAt:future }));
    for (const i of [15,16,17]) {
      await assertFails(getDocFromServer(invite(prof,token(i))));
      const direct = writeBatch(prof);
      writes(direct,prof,'prof',token(i),'tamper',i === 16 ? 'banned' : 'student',1);
      await assertFails(direct.commit());
    }
    await assertFails(getDocsFromServer(query(collection(prof,'_rosterAdditions'), limit(1))));
    await assertSucceeds(issue(student,token(6),offer('tamper','student')));
    for (const skip of ['row','seat','token','marker','']) {
      const db = skip ? prof : client('cross');
      const batch = writeBatch(db);
      writes(batch, db, skip ? 'prof' : 'cross', token(6),'tamper','student',1,undefined,skip);
      await assertFails(batch.commit());
    }
    const forged = writeBatch(prof);
    writes(forged,prof,'prof',token(6),'tamper','pupil',1);
    await assertFails(forged.commit());
    const count = writeBatch(prof);
    writes(count,prof,'prof',token(6),'tamper','student',2);
    await assertFails(count.commit());
    assert.equal((await getDocFromServer(event(prof,'tamper'))).get('reservedSeatCount'),0);
  });

  await suite.test('last-seat and same-token races each commit once', async () => {
    for (const [id, codes] of [['race',[7,7]],['last',[8,9]]]) {
      await assertSucceeds(issue(student,token(codes[0]),offer(id,'student')));
      if (codes[1] !== codes[0]) await assertSucceeds(issue(pupil,token(codes[1]),offer(id,'pupil')));
      let arrivals = 0, release;
      const ready = new Promise(resolve => { release = resolve; });
      const onRead = async () => { if (++arrivals === 2) release(); await ready; };
      const results = await Promise.allSettled([
        redeem(prof,'prof',token(codes[0]),id,onRead),redeem(admin,'admin',token(codes[1]),id,onRead),
      ]);
      assert.equal(arrivals,2);
      assert.equal(results.filter(result => result.status === 'fulfilled').length,1,JSON.stringify(results));
      assert.equal((await getDocFromServer(event(prof,id))).get('reservedSeatCount'),1);
    }
  });

  await suite.test('consent addition races with self-signup for the same enrollment', async () => {
    const id = 'self-race';
    await assertSucceeds(issue(student,token(10),offer(id,'student')));
    let arrivals = 0, release;
    const ready = new Promise(resolve => { release = resolve; });
    const onRead = async () => { if (++arrivals === 2) release(); await ready; };
    let firstSignupRead = true;
    const results = await Promise.allSettled([
      redeem(prof,'prof',token(10),id,onRead),
      runTransaction(student, async tx => {
        const item = await tx.get(event(student,id));
        const enrollment = await tx.get(row(student,id,'student'));
        if (enrollment.exists() || item.get('reservedSeatCount') !== 0) throw new Error('ALREADY_ENROLLED');
        if (firstSignupRead) {
          firstSignupRead = false;
          await onRead();
        }
        const timestamp = serverTimestamp();
        tx.set(enrollment.ref, { activityId:id, studentId:'student', status:'ACTIVE', createdAt:timestamp, updatedAt:timestamp });
        tx.update(item.ref,{reservedSeatCount:1,updatedAt:timestamp});
      }),
    ]);
    assert.equal(arrivals,2);
    assert.equal(results.filter(result => result.status === 'fulfilled').length,1);
    assert.equal((await getDocFromServer(event(prof,id))).get('reservedSeatCount'),1);
    assert.equal((await getDocFromServer(row(student,id,'student'))).get('status'),'ACTIVE');
  });

  await suite.test('concurrent removal or self-cancellation cannot lose a new reservation', async () => {
    const id = 'remove-race';
    await assertSucceeds(issue(pupil,token(11),offer(id,'pupil')));
    let arrivals = 0, release;
    const ready = new Promise(resolve => { release = resolve; });
    const onRead = async () => { if (++arrivals === 2) release(); await ready; };
    const cancel = (db, manager) => {
      let first = true;
      return runTransaction(db, async tx => {
        const enrollment = await tx.get(row(db,id,'student'));
        const item = await tx.get(event(db,id));
        if (enrollment.get('status') !== 'ACTIVE') throw new Error('CLOSED');
        if (first) { first = false; await onRead(); }
        const timestamp = serverTimestamp();
        tx.update(enrollment.ref,{
          status:'CANCELLED', cancelledFromUpdatedAt:enrollment.get('updatedAt'),
          cancellationReason:manager ? 'Prijavu je otkazao organizator aktivnosti.' : 'Promena plana',
          updatedAt:timestamp,
        });
        tx.update(item.ref,{reservedSeatCount:item.get('reservedSeatCount')-1,updatedAt:timestamp});
        if (manager) tx.set(doc(db,'_rosterRemovals',id),{enrollmentId:enrollment.id,updatedAt:timestamp});
      });
    };
    const results = await Promise.allSettled([
      redeem(prof,'prof',token(11),id,onRead), cancel(admin,true), cancel(student,false),
    ]);
    const added = (await getDocFromServer(row(pupil,id,'pupil'))).exists();
    const active = (await getDocFromServer(row(student,id,'student'))).get('status') === 'ACTIVE';
    assert.equal((await getDocFromServer(event(prof,id))).get('reservedSeatCount'), Number(added) + Number(active));
    assert.ok(results.some(result => result.status === 'fulfilled'));
  });
});
