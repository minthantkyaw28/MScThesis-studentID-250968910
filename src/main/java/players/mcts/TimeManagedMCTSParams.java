package players.mcts;

import players.PlayerConstants;

import java.util.Arrays;

import static players.mcts.MCTSEnums.Information.Open_Loop;
import static players.mcts.MCTSEnums.RolloutTermination.EXACT;
import static players.mcts.MCTSEnums.SelectionPolicy.ROBUST;
import static players.mcts.MCTSEnums.Strategies.RANDOM;
import static players.mcts.MCTSEnums.TreePolicy.UCB_Tuned;

/**
 * Parameters for the time-managed MCTS agent that reproduces Baier and Winands (2016).
 * <p>
 * Two jobs. First, it registers every strategy parameter so it can be set from JSON (an unregistered key is
 * silently dropped by TunableParameters.loadFromJSON, so anything not listed here would quietly fall back to
 * baseline behaviour). Second, it re-defaults the engine to the paper's Section V configuration, so that every
 * strategy config inherits an identical engine and cannot drift from file to file.
 * <p>
 * NOTE ON PACKAGE. These classes sit in players.mcts rather than a separate package because the search
 * internals they extend (actionValues, timeTaken, oneSearchIteration) are package-private. This follows the
 * framework's own convention: OMATreeNode and MCGSNode are SingleTreeNode subclasses living here too.
 * No existing TAG file is modified.
 */
public class TimeManagedMCTSParams extends MCTSParams {

    // ---- which strategy is active -------------------------------------------------------------------
    public TimeManagementStrategy timeManagement = TimeManagementStrategy.EXP_MOVES;

    // ---- the sudden-death bank ----------------------------------------------------------------------
    /** Budget for the WHOLE game, per player, in the units of budgetType. The paper uses 20s; we use 5s. */
    public int gameBudget = 5000;
    /** Fallback for the EXP-MOVES estimator: mean game length in plies. Overridden by moveEstimatorFile. */
    public double avgGameLength = 37.0;
    /** Optional file of "movesMade expectedRemaining" pairs, one per line, learned from self-play. */
    public String moveEstimatorFile = "";
    /** Never plan a search shorter than this (a search of 0 would return a random move). */
    public int minMoveBudget = 5;

    // ---- semi-dynamic -------------------------------------------------------------------------------
    public double fOpening = 1.0;   // OPEN. Paper's Connect-4 best: 2.25
    public double midA = 0.0;       // MID height.   Paper: 2.5
    public double midB = 30.0;      // MID centre.   Paper: 30
    public double midC = 20.0;      // MID width.    Paper: 20

    // ---- dynamic: keep searching --------------------------------------------------------------------
    public double fBehind = 1.5;    // BEHIND extension factor
    public double vBehind = 0.6;    // BEHIND trigger: root best-move win rate below this
    public int lBehind = 1;         // BEHIND-L loop count
    public double fUnstable = 0.75; // UNST extension factor
    public int lUnstable = 1;       // UNST-L loop count
    public double fClose = 1.5;     // CLOSE extension factor
    public double dClose = 0.8;     // CLOSE trigger: relative visit difference below this
    public int lClose = 1;          // CLOSE-L loop count

    // ---- dynamic: early stopping --------------------------------------------------------------------
    /** Proportion of remaining iterations assumed to reach the second-best move. 1.0 = safe. */
    public double pEarlyStop = 1.0;
    /** Multiplies the planned per-move budget, redistributing time saved by stopping early. */
    public double fEarlyStop = 1.0;
    /** How often to test the early-stop criterion, in iterations. The paper uses 50. */
    public int earlyStopCheckInterval = 50;

    public TimeManagedMCTSParams() {
        super();

        // -- the strategy and its parameters ----------------------------------------------------------
        // Registered as a String rather than the enum so that JSON stays plain text and a typo is caught
        // explicitly in _reset() rather than silently.
        addTunableParameter("timeManagement", "EXP_MOVES",
                Arrays.stream(TimeManagementStrategy.values()).map(Enum::name).toList());
        addTunableParameter("gameBudget", 5000, Arrays.asList(1000, 2000, 5000, 10000, 20000));
        addTunableParameter("avgGameLength", 37.0, Arrays.asList(20.0, 37.0, 42.0, 60.0));
        addTunableParameter("moveEstimatorFile", "");
        addTunableParameter("minMoveBudget", 5);

        addTunableParameter("fOpening", 1.0, Arrays.asList(1.0, 1.5, 2.0, 2.25, 2.5, 3.0));
        addTunableParameter("midA", 0.0, Arrays.asList(0.0, 1.0, 2.5, 5.0));
        addTunableParameter("midB", 30.0, Arrays.asList(10.0, 20.0, 30.0, 40.0));
        addTunableParameter("midC", 20.0, Arrays.asList(5.0, 10.0, 20.0, 30.0));

        addTunableParameter("fBehind", 1.5, Arrays.asList(0.5, 0.75, 1.0, 1.5, 2.0));
        addTunableParameter("vBehind", 0.6, Arrays.asList(0.4, 0.5, 0.6, 0.7));
        addTunableParameter("lBehind", 1, Arrays.asList(1, 2, 3, 4));
        addTunableParameter("fUnstable", 0.75, Arrays.asList(0.5, 0.75, 1.0, 1.5));
        addTunableParameter("lUnstable", 1, Arrays.asList(1, 2, 3, 4));
        addTunableParameter("fClose", 1.5, Arrays.asList(0.5, 0.75, 1.0, 1.5, 2.0));
        addTunableParameter("dClose", 0.8, Arrays.asList(0.2, 0.5, 0.8, 1.0));
        addTunableParameter("lClose", 1, Arrays.asList(1, 2, 3, 4));

        addTunableParameter("pEarlyStop", 1.0, Arrays.asList(0.5, 0.7, 0.8, 0.9, 1.0));
        addTunableParameter("fEarlyStop", 1.0, Arrays.asList(1.0, 2.0, 3.0, 5.0, 8.0));
        addTunableParameter("earlyStopCheckInterval", 50, Arrays.asList(10, 25, 50, 100));

        // -- the paper's Section V engine, as the default for every strategy config --------------------
        // These must go through addTunableParameter, not setParameterValue. loadFromJSON falls back to each
        // parameter's *registered default* for any key a JSON file omits, so setting only the current value
        // would be silently undone the moment a config was loaded. Re-registering changes the default itself,
        // which a JSON file can still override explicitly.
        addTunableParameter("treePolicy", UCB_Tuned, Arrays.asList(MCTSEnums.TreePolicy.values()));
        // ROBUST is mandatory, not cosmetic: CLOSE and STOP reason about visit counts, and are only valid
        // if the most-visited move is the one actually played.
        addTunableParameter("selectionPolicy", ROBUST, Arrays.asList(MCTSEnums.SelectionPolicy.values()));
        addTunableParameter("information", Open_Loop, Arrays.asList(MCTSEnums.Information.values()));
        addTunableParameter("rolloutType", RANDOM, Arrays.asList(MCTSEnums.Strategies.values()));
        addTunableParameter("rolloutLength", 1000, Arrays.asList(0, 3, 10, 30, 100, 1000));
        addTunableParameter("rolloutTermination", EXACT, Arrays.asList(MCTSEnums.RolloutTermination.values()));
        addTunableParameter("reuseTree", false);              // no pondering, no cross-move tree transfer
        addTunableParameter("K", 1.3, Arrays.asList(0.03, 0.1, 0.3, 1.0, 1.3, 3.0, 10.0));
        addTunableParameter("budgetType", PlayerConstants.BUDGET_TIME, Arrays.asList(PlayerConstants.values()));
        addTunableParameter("budget", 250, Arrays.asList(100, 250, 1000, 3000, 10000));
        addTunableParameter("instantiationClass", "players.mcts.TimeManagedMCTSPlayer");

        _reset();
    }

    @Override
    public void _reset() {
        super._reset();
        // Registered parameters may not exist yet on the first _reset() call from the MCTSParams
        // constructor, which runs before ours has added them.
        if (getParameterValue("timeManagement") == null) return;

        String strategyName = (String) getParameterValue("timeManagement");
        try {
            timeManagement = TimeManagementStrategy.valueOf(strategyName.trim().toUpperCase().replace('-', '_'));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown timeManagement strategy '" + strategyName
                    + "'. Valid values: " + Arrays.toString(TimeManagementStrategy.values()));
        }

        gameBudget = (int) getParameterValue("gameBudget");
        avgGameLength = (double) getParameterValue("avgGameLength");
        moveEstimatorFile = (String) getParameterValue("moveEstimatorFile");
        minMoveBudget = (int) getParameterValue("minMoveBudget");

        fOpening = (double) getParameterValue("fOpening");
        midA = (double) getParameterValue("midA");
        midB = (double) getParameterValue("midB");
        midC = (double) getParameterValue("midC");

        fBehind = (double) getParameterValue("fBehind");
        vBehind = (double) getParameterValue("vBehind");
        lBehind = (int) getParameterValue("lBehind");
        fUnstable = (double) getParameterValue("fUnstable");
        lUnstable = (int) getParameterValue("lUnstable");
        fClose = (double) getParameterValue("fClose");
        dClose = (double) getParameterValue("dClose");
        lClose = (int) getParameterValue("lClose");

        pEarlyStop = (double) getParameterValue("pEarlyStop");
        fEarlyStop = (double) getParameterValue("fEarlyStop");
        earlyStopCheckInterval = (int) getParameterValue("earlyStopCheckInterval");
    }

    @Override
    protected TimeManagedMCTSParams _copy() {
        return new TimeManagedMCTSParams();
    }

    /** How many times the extension check may fire for the active strategy. */
    public int extensionLoops() {
        return switch (timeManagement) {
            case BEHIND -> 1;
            case BEHIND_L -> Math.max(1, lBehind);
            case UNST -> 1;
            case UNST_L -> Math.max(1, lUnstable);
            case CLOSE -> 1;
            case CLOSE_L -> Math.max(1, lClose);
            default -> 0;
        };
    }

    /** The extension factor for the active strategy. */
    public double extensionFactor() {
        return switch (timeManagement) {
            case BEHIND, BEHIND_L -> fBehind;
            case UNST, UNST_L -> fUnstable;
            case CLOSE, CLOSE_L -> fClose;
            default -> 0.0;
        };
    }
}
