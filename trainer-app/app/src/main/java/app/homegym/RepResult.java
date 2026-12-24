package app.homegym;

/** One counted rep. Field for field what SAVING.schema.json "rep" stores, in the stored units:
 *  lb per arm, inches, in/s, lb*in, lb*in/s, board milliseconds. Filled by RepCounter, then never changed. */
final class RepResult {
    int number;                                   // 1-based across all parts of the turn
    long beginWallMs,endWallMs,beginMs,endMs;     // wall clock; board clock
    double base,chains,ecc,flex,spotted;          // setting in force; spotted <= 0
    double averageWeight,maxWeight;
    double averageSpeed,maxUp,maxDown,meanUp,meanDown,boardMeanUp;   // down speeds <= 0
    double maxPower,speedAtMaxPower,weightAtMaxPower,work;
    long maxPowerMs,maxRangeMs;
    double low,high,range,distance;
    double upFrom,upTo,downFrom,downTo;
    long upFromMs,upToMs,downFromMs,downToMs;
    double lowInRange,highInRange;                // min/maxPosRelativeToBaselineNormalized
    String leftArm,rightArm;                      // Grounded, ExtendedNotMoving, ExtendedMoving
    double volume;
    float[] tension,power;                        // thinned curves for the live graph and Ghost, not uploaded
}
