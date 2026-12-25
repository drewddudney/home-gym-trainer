package app.homegym;

/** Which version of the code that decides about weight this is. MotorCodeTest knows that code: it fails when a line of it changes, and says what to do.
 *  The owner's weight limit is good for one revision only (WeightLimit). */
final class MotorCode {
    static final int REVISION=2;
    private MotorCode(){}
}
