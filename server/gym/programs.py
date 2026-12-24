"""Programs: which ones there are (starter/programs.json), and where each person is in his.

A person can have begun several, but only the newest one that is not over counts. The app begins another one first and
ends the old one after it, so a start is never refused because something is running.
"""
import uuid

from .checks import Missing, now, stamp, valid_id


class Programs:
    def __init__(self, library, recordings):
        self.library, self.recordings, self.store = library, recordings, library.store
        self._days = {day['id']: day for program in library.programs.values() for day in program['programWorkouts']}

    # ------------------------------------------------------------ what there is
    def one(self, ident):
        found = self.library.programs.get(valid_id(ident))
        if found is None:
            raise Missing('No such program')
        return found

    def days(self, ident):
        return self.one(ident)['programWorkouts']

    def day(self, uid, ident):
        """The workout of one day, with its place in the program."""
        day = self._days.get(valid_id(ident))
        if day is None:
            raise Missing('No such program workout')
        return dict(self.library.workout(uid, day['workoutId']), programWorkoutId=day['id'],
                    **{key: day[key] for key in ('programId', 'programWeek', 'programDay', 'workoutNumber')})

    def tiles(self, uid, only_finished=False):
        done = self.finished(uid)
        return [{'type': 'PROGRAM', 'programId': ident, 'title': row['name'], 'assetId': None, 'targetArea': row['targetArea'],
                 'level': row['level'], 'weeks': row['weeks'], 'workoutsPerWeek': row['workoutsPerWeek'],
                 'coachId': None, 'coachName': '', 'goalIds': [], 'trainingGoalIds': [], 'completed': ident in done}
                for ident, row in self.library.programs.items() if ident in done or not only_finished]

    def shelf(self, uid):
        return [{'title': 'Starter Programs', 'type': 'PROGRAMS', 'tiles': self.tiles(uid)}]

    # ------------------------------------------------------------ where somebody is
    def _done(self, enrollment):
        with self.recordings.store.read() as db:
            return {row[0] for row in db.execute(
                "SELECT json_extract(start,'$.programWorkoutId') FROM recordings WHERE state='finished' AND uid=? AND "
                "json_extract(start,'$.programEnrollmentId')=?", (enrollment['uid'], enrollment['id']))}

    def _shown(self, row):
        days, done = self.days(row['program_id']), self._done(row)
        left = next((day for day in days if day['id'] not in done), None)
        shown = {'id': row['id'], 'userId': row['uid'], 'programId': row['program_id'], 'startedAt': row['began_at'],
                 'status': 'COMPLETED' if not left else 'STOPPED' if row['ended_at'] else 'STARTED',
                 'completedWorkouts': [{'workoutNumber': day['workoutNumber'], 'programWorkoutId': day['id']}
                                       for day in days if day['id'] in done]}
        return dict(shown, nextProgramWorkoutId=left['id'], nextWorkoutId=left['workoutId'],
                    nextWorkoutNumber=left['workoutNumber']) if left else shown

    def enrollments(self, uid):
        """The newest first. One in a program that has left the list is not shown."""
        with self.store.read() as db:
            rows = db.execute('SELECT * FROM enrollments WHERE uid=? ORDER BY rowid DESC', (uid,)).fetchall()
        return [self._shown(row) for row in rows if row['program_id'] in self.library.programs]

    def current(self, uid):
        return next((row for row in self.enrollments(uid) if row['status'] == 'STARTED'), None)

    def finished(self, uid):
        return {row['programId'] for row in self.enrollments(uid) if row['status'] == 'COMPLETED'}

    def begin(self, uid, body):
        program = self.one(body.get('programId') if isinstance(body, dict) else None)['id']
        with self.store.write() as db:           # first the lock, then the look: the same request may come twice at once
            held = self.current(uid)
            if held and held['programId'] == program:
                return held
            db.execute('INSERT INTO enrollments VALUES(?,?,?,?,NULL)', (str(uuid.uuid4()), uid, program, stamp(now())))
        return self.current(uid)

    def leave(self, uid, ident):
        with self.store.write() as db:
            if not db.execute('UPDATE enrollments SET ended_at=COALESCE(ended_at,?) WHERE id=? AND uid=?',
                              (stamp(now()), ident, uid)).rowcount:
                raise Missing('No such program')

    def calendar(self, uid, today, daily):
        """Today's cards: the workout planned for the day and the next one of a program."""
        tiles = [{'workoutId': body['id'], 'type': 'CUSTOM_WORKOUT', 'title': body['title'], 'level': body.get('level') or '',
                  'completed': False, 'chips': [{'label': 'Daily Lift'}]} for body in daily]
        held = self.current(uid)
        if held:
            body = self.day(uid, held['nextProgramWorkoutId'])
            tiles.append({'workoutId': body['id'], 'type': 'PROGRAM_WORKOUT', 'title': body['title'], 'level': body['level'],
                          'completed': False, 'chips': [], 'programWorkoutsData': {
                              'programWorkoutId': body['programWorkoutId'], 'programId': body['programId'],
                              'programName': self.one(body['programId'])['name']}})
        return {'dailySchedules': [{'date': today.isoformat(), 'tiles': tiles}]}
