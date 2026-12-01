import { Timestamp } from 'firebase-admin/firestore';

export const firstAdminUid = 'fb05-admin-01';
export const seedMarkerPath = '_internal/fb05Seed';
const day = 86_400_000;
const referenceDate = Date.UTC(2026, 11, 8);
const at = (days, hours = 0) => Timestamp.fromMillis(referenceDate + days * day + hours * 3_600_000);
const createdAt = at(-75);
const audit = { createdAt, updatedAt: createdAt };

const id = (kind, index) => `fb05-${kind}-${String(index + 1).padStart(2, '0')}`;
const pairId = (parent, uid) =>
  `v1.${Buffer.from(parent).toString('base64url')}.${Buffer.from(uid).toString('base64url')}`;
const row = (collection, documentId, fields) => ({ path: `${collection}/${documentId}`, fields });

export function fixtures() {
  const catalog = [
    ['Akademija Svetionik', 'Zrenjanin', 'Digitalne veštine i savremeni mediji.', 'Digitalni dizajn', 'Razvoj softvera'],
    ['Visoka škola Horizont', 'Kraljevo', 'Primena tehnologije u zaštiti životne sredine.', 'Ekološko inženjerstvo', 'Obnovljiva energija'],
    ['Institut Plava Linija', 'Sombor', 'Kreativni programi povezani sa lokalnom zajednicom.', 'Vizuelne komunikacije', 'Kulturni menadžment'],
  ];
  const schools = catalog.map(([name, city, description], i) =>
    row('schools', id('school', i), { name, city, description, ...audit }));
  const programs = catalog.flatMap(([, , , ...titles], i) => titles.map((title, j) =>
    row('programs', id('program', i * 2 + j), {
      schoolId: id('school', i), title, description: `Predmeti i praktični projekti iz oblasti: ${title}.`, ...audit,
    })));

  const users = [
    ['ADMIN', 'admin', 'Demo administrator', 2],
    ['PROFESSOR', 'professor', 'Demo profesor', 5],
    ['STUDENT', 'student', 'Demo student', 30],
    ['HIGHSCHOOL_STUDENT', 'highschool', 'Demo srednjoškolac', 3],
  ].flatMap(([role, kind, label, count]) => Array.from({ length: count }, (_, i) => {
    const uid = id(kind, i);
    return {
      uid, role, email: `${uid}@example.invalid`, displayName: `${label} ${i + 1}`,
      ...(role === 'PROFESSOR' || role === 'STUDENT' ? { schoolId: id('school', i % 3) } : {}),
    };
  }));

  const events = [
    ['Od ideje do prototipa', 'WORKSHOP', -35, 4, 4],
    ['Obilazak energetske laboratorije', 'SCHOOL_TOUR', -22, 12, 3],
    ['Sajam kreativnih studija', 'FAIR', -10, 35, 0],
    ['Otvorena vrata digitalnog studija', 'SCHOOL_TOUR', 9, 12, 5],
    ['Radionica merenja kvaliteta vode', 'WORKSHOP', 20, 6, 6],
    ['Priprema portfolija', 'WORKSHOP', 35, 8, 3],
    ['Susret sa studentskim timovima', 'FAIR', 51, 45, 9],
    ['Dan obnovljive energije', 'FAIR', 72, 20, 4],
    ['Obilazak galerije i ateljea', 'SCHOOL_TOUR', 98, 15, 2],
    ['Prvi koraci u programiranju', 'WORKSHOP', 130, 10, 0],
  ];
  const enrollments = [];
  const activities = events.map(([title, type, offset, capacity, reservedSeatCount], i) => {
    const activityId = id('activity', i);
    const schoolId = id('school', i % 3);
    const professors = users.filter((user) => user.role === 'PROFESSOR' && user.schoolId === schoolId);
    const participants = [id('highschool', i % 3), ...Array.from({ length: 10 }, (_, j) =>
      id('student', (i * 3 + j) % 30))];
    participants.slice(0, reservedSeatCount + 1).forEach((studentId, j) => {
      if (i === 4 && j === reservedSeatCount) return;
      const cancelled = j === reservedSeatCount;
      const status = cancelled ? 'CANCELLED' : offset < 0 ? 'COMPLETED' : 'ACTIVE';
      enrollments.push(row('enrollments', pairId(activityId, studentId), {
        activityId, studentId, status, createdAt: at(offset < 0 ? offset - 4 : -12),
        updatedAt: at(status === 'COMPLETED' ? offset + 1 : offset < 0 ? offset - 2 : -11),
        ...(cancelled ? { cancellationReason: 'Promena rasporeda.' } : {}),
        ...(status === 'COMPLETED' ? { completionNote: 'Upoznao sam tim i isprobao opremu.' } : {}),
      }));
    });
    return row('activities', activityId, {
      schoolId, authorId: professors[Math.floor(i / 3) % professors.length].uid,
      title, description: `${title}. Program obuhvata praktičan primer i razgovor sa mentorima.`,
      type, startsAt: at(offset, 9), endsAt: at(offset, 11), location: 'Glavna zgrada, sala za radionice',
      capacity, cost: 0, status: 'PUBLISHED', reservedSeatCount, ...audit,
    });
  });

  const topics = [
    ['Da li mi treba prethodno iskustvo?', 'Zanima me šta treba da znam pre radionice.', 'radionice'],
    ['Mogu li da obiđem laboratoriju?', 'Voleo bih da vidim opremu i upoznam mentore.', 'obilazak'],
    ['Šta da uključim u portfolio?', 'Da li mogu da pokažem i školske projekte?', 'portfolio'],
    ['Kako izgleda prva godina?', 'Zanima me raspored praktične nastave.', 'nastava'],
    ['Da li postoji grupni rad?', 'Voleo bih da radim na projektu sa drugim polaznicima.', 'projekti'],
  ];
  const answers = [];
  const votes = [];
  const questions = topics.map(([title, body, tag], i) => {
    const questionId = id('question', i);
    const acceptedAnswerId = id('answer', i * 2);
    const authorId = id('highschool', i % 3);
    const response = [
      'Radionica počinje uvodnom vežbom i mentor pomaže na svakom koraku.',
      'Na zakazanom obilasku demonstriramo najvažnije instrumente.',
      'Da, izdvoji dva primera i opiši šta si uradio na svakom.',
      'Praktična nastava počinje malim zadacima uz konsultacije.',
      'U drugom delu radionice radi se u timovima od tri osobe.',
    ][i];
    answers.push(row('answers', acceptedAnswerId, {
      questionId, authorId: id('professor', i % 3), body: response, status: 'PUBLISHED',
      upvoteCount: 1, createdAt: at(-18 + i), updatedAt: at(-18 + i),
    }), row('answers', id('answer', i * 2 + 1), {
      questionId, authorId: id('student', i), body: 'Meni je pomoglo da pripremim pitanja pre dolaska.',
      status: 'PUBLISHED', upvoteCount: 0, createdAt: at(-17 + i), updatedAt: at(-17 + i),
    }));
    votes.push(row('answerVotes', pairId(acceptedAnswerId, authorId), {
      answerId: acceptedAnswerId, userId: authorId, value: 1, createdAt: at(-16 + i),
    }));
    return row('questions', questionId, {
      authorId, schoolId: id('school', i % 3), title, body, tags: [tag], acceptedAnswerId,
      status: 'PUBLISHED', publishedAnswerCount: 2, createdAt: at(-20 + i), updatedAt: at(-16 + i),
    });
  });

  return { users, catalog: [...schools, ...programs], content: [...activities, ...enrollments, ...questions, ...answers, ...votes] };
}
