package app.homegym;

/** Which way of controlling weight this is. REVISION goes up only when the trainer pulls in another way than before: other weights, another rise,
 *  another way of going off. Not for a sound, a button or a tidied line. MotorCodeTest fails when a line of that code changes, so that somebody decides.
 *  A weight limit the owner chose with any revision from SINCE on stays (WeightLimit). A new REVISION is the new SINCE, too. */
final class MotorCode {
    static final int REVISION=3,SINCE=1;
    private MotorCode(){}
}
