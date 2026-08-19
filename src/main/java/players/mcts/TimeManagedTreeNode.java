package players.mcts;

import core.actions.AbstractAction;
import players.PlayerConstants;
import utilities.ElapsedCpuTimer;

import java.util.Map;

import static players.PlayerConstants.*;

/**
 * The dynamic half of Baier and Winands (2016): decisions taken while a search is running.
 * <p>
 * Two families, and they pull in opposite directions.
 * <ul>
 *   <li><b>Extension</b> (BEHIND, UNST, CLOSE and their looping variants): let the planned search finish,
 *       then look at the root. If the position still looks unresolved, keep searching for a further
 *       factor * (time already used). Shifts time towards the opening, where those triggers fire most.</li>
 *   <li><b>Early stop</b> (STOP_A, STOP_B, STOP): check every 50 iterations whether the second-most-visited
 *       move could still overtake the most-visited one in the iterations that remain. If it cannot, the
 *       answer will not change, so stop and keep the time.</li>
 * </ul>
 * Both families read only root statistics, so both are domain independent.
 */
public class TimeManagedTreeNode extends SingleTreeNode {

    /** Set when the last search terminated early rather than exhausting its budget. */
    protected boolean lastSearchStoppedEarly;
    /** Iterations run by the last search, across any extensions. */
    protected int lastSearchIterations;

    @Override
    public void mctsSearch(long initialisationTime) {
        TimeManagedMCTSParams p = params instanceof TimeManagedMCTSParams tm ? tm : null;
        if (p == null) {
            super.mctsSearch(initialisationTime);
            return;
        }
        lastSearchStoppedEarly = false;
        lastSearchIterations = 0;

        if (p.timeManagement.isEarlyStop()) {
            earlyStoppingSearch(initialisationTime, p);
        } else if (p.timeManagement.isExtension()) {
            extendingSearch(initialisationTime, p);
        } else {
            super.mctsSearch(initialisationTime);   // EXP_MOVES, OPEN, MID: nothing to do in the loop
        }
    }

    // -------------------------------------------------------------------------------------------------
    // BEHIND / UNST / CLOSE
    // -------------------------------------------------------------------------------------------------

    /**
     * Runs the planned search, then repeatedly tests the strategy's trigger and searches on if it fires.
     * Each extension is worth factor * (budget used by the segment that just finished), so for the plain
     * (non-looping) variants this is exactly the paper's "continue for f * timeUsed".
     */
    protected void extendingSearch(long initialisationTime, TimeManagedMCTSParams p) {
        int plannedBudget = params.budget;
        double totalTime = 0.0;
        int totalIterations = 0;

        super.mctsSearch(initialisationTime);
        totalTime += timeTaken;
        totalIterations += iterationsOfLastSegment();

        double lastSegmentBudget = plannedBudget;
        int loops = p.extensionLoops();
        double factor = p.extensionFactor();

        try {
            for (int i = 0; i < loops; i++) {
                if (!extensionTriggerFires(p)) break;
                int extension = (int) Math.round(factor * lastSegmentBudget);
                if (extension < 1) break;
                params.budget = extension;
                super.mctsSearch(0);
                totalTime += timeTaken;
                totalIterations += iterationsOfLastSegment();
                lastSegmentBudget = extension;
            }
        } finally {
            params.budget = plannedBudget;
        }

        // Report the true total so the player debits the bank by what was really spent.
        timeTaken = totalTime;
        initialisationTimeTaken = initialisationTime;
        lastSearchIterations = totalIterations;
    }

    /** Whether the active strategy wants more search time, judged from the root only. */
    protected boolean extensionTriggerFires(TimeManagedMCTSParams p) {
        switch (p.timeManagement) {
            case BEHIND:
            case BEHIND_L: {
                double winRate = valueOfMostVisitedAction();
                return !Double.isNaN(winRate) && winRate < p.vBehind;
            }
            case UNST:
            case UNST_L: {
                AbstractAction mostVisited = mostVisitedAction();
                AbstractAction highestValued = highestValuedAction();
                return mostVisited != null && highestValued != null && !mostVisited.equals(highestValued);
            }
            case CLOSE:
            case CLOSE_L: {
                int[] topTwo = topTwoVisitCounts();
                if (topTwo[0] <= 0 || topTwo[1] <= 0) return false;
                // Relative visit difference. Small means the two candidates are still close together.
                double relativeDifference = (topTwo[0] - topTwo[1]) / (double) topTwo[0];
                return relativeDifference < p.dClose;
            }
            default:
                return false;
        }
    }

    // -------------------------------------------------------------------------------------------------
    // STOP_A / STOP_B / STOP
    // -------------------------------------------------------------------------------------------------

    /**
     * The standard search loop, with one addition: every earlyStopCheckInterval iterations, ask whether the
     * runner-up could still catch the leader. The loop body mirrors SingleTreeNode.mctsSearch so that budget
     * accounting stays identical; only the extra stopping test is new.
     */
    protected void earlyStoppingSearch(long initialisationTime, TimeManagedMCTSParams p) {
        initialiseRootMetrics();
        initialisationTimeTaken = initialisationTime;

        double avgTimeTaken;
        long remaining;
        int remainingLimit = params.breakMS;
        ElapsedCpuTimer elapsedTimer = new ElapsedCpuTimer();
        if (params.budgetType == BUDGET_TIME)
            elapsedTimer.setMaxTimeMillis(params.budget - initialisationTime);

        int numIters = 0;
        boolean stop = false;
        int interval = Math.max(1, p.earlyStopCheckInterval);

        while (!stop) {
            forwardModel.reset();
            switch (params.information) {
                case Closed_Loop:
                    setActionsFromOpenLoopState(state);
                    break;
                case Open_Loop:
                    setActionsFromOpenLoopState(state.copy());
                    copyCount++;
                    break;
                case Information_Set:
                    if (redeterminisationPlayer == -1)
                        redeterminisationPlayer = decisionPlayer;
                    setActionsFromOpenLoopState(state.copy(redeterminisationPlayer));
                    copyCount++;
                    break;
            }

            oneSearchIteration();
            numIters++;

            PlayerConstants budgetType = params.budgetType;
            if (budgetType == BUDGET_TIME) {
                remaining = elapsedTimer.remainingTimeMillis();
                avgTimeTaken = (double) elapsedTimer.elapsedMillis() / numIters;
                stop = remaining <= 2 * avgTimeTaken || remaining <= remainingLimit;
            } else if (budgetType == BUDGET_ITERATIONS) {
                stop = numIters >= params.budget;
            } else if (budgetType == BUDGET_FM_CALLS) {
                stop = fmCallsCount > params.budget || numIters > params.budget;
            } else if (budgetType == BUDGET_COPY_CALLS) {
                stop = copyCount > params.budget || numIters > params.budget;
            } else if (budgetType == BUDGET_FMANDCOPY_CALLS) {
                stop = (copyCount + fmCallsCount) > params.budget || numIters > params.budget;
            }

            if (!stop && numIters % interval == 0) {
                double itersLeft = estimateRemainingIterations(elapsedTimer, numIters);
                if (bestMoveIsSafe(itersLeft, p.pEarlyStop)) {
                    stop = true;
                    lastSearchStoppedEarly = true;
                }
            }
        }

        timeTaken = elapsedTimer.elapsedMillis();
        lastSearchIterations = numIters;
    }

    /**
     * The paper's termination criterion (eq. 9): the leader is safe once its visit lead exceeds the number of
     * remaining iterations that could plausibly go to the runner-up. pEarlyStop = 1 is the conservative
     * reading, in which every remaining iteration might favour the challenger; below 1 relaxes it, trading a
     * small chance of a changed answer for more time saved.
     */
    protected boolean bestMoveIsSafe(double remainingIterations, double pEarlyStop) {
        if (remainingIterations <= 0) return true;
        int[] topTwo = topTwoVisitCounts();
        if (topTwo[0] <= 0) return false;
        return (topTwo[0] - topTwo[1]) > pEarlyStop * remainingIterations;
    }

    /** How many more iterations this search can afford, in whatever currency the budget is denominated. */
    protected double estimateRemainingIterations(ElapsedCpuTimer timer, int itersSoFar) {
        switch (params.budgetType) {
            case BUDGET_TIME: {
                long elapsed = timer.elapsedMillis();
                if (elapsed <= 0 || itersSoFar <= 0) return Double.MAX_VALUE;
                double msPerIteration = elapsed / (double) itersSoFar;
                return Math.max(0.0, timer.remainingTimeMillis() / msPerIteration);
            }
            case BUDGET_ITERATIONS:
                return Math.max(0, params.budget - itersSoFar);
            case BUDGET_FM_CALLS:
                return remainingByRatio(params.budget - fmCallsCount, fmCallsCount, itersSoFar);
            case BUDGET_COPY_CALLS:
                return remainingByRatio(params.budget - copyCount, copyCount, itersSoFar);
            case BUDGET_FMANDCOPY_CALLS: {
                int used = copyCount + fmCallsCount;
                return remainingByRatio(params.budget - used, used, itersSoFar);
            }
            default:
                return Double.MAX_VALUE;
        }
    }

    private double remainingByRatio(int budgetLeft, int used, int itersSoFar) {
        if (used <= 0 || itersSoFar <= 0) return Double.MAX_VALUE;
        double perIteration = used / (double) itersSoFar;
        return Math.max(0.0, budgetLeft / perIteration);
    }

    // -------------------------------------------------------------------------------------------------
    // Root statistics. Everything the strategies need comes from here.
    // -------------------------------------------------------------------------------------------------

    /** Visit counts of the most- and second-most-visited root actions, in that order. */
    protected int[] topTwoVisitCounts() {
        int best = 0, second = 0;
        for (ActionStats stats : actionValues.values()) {
            if (stats == null) continue;
            if (stats.nVisits > best) {
                second = best;
                best = stats.nVisits;
            } else if (stats.nVisits > second) {
                second = stats.nVisits;
            }
        }
        return new int[]{best, second};
    }

    protected AbstractAction mostVisitedAction() {
        AbstractAction best = null;
        int bestVisits = -1;
        for (Map.Entry<AbstractAction, ActionStats> entry : actionValues.entrySet()) {
            ActionStats stats = entry.getValue();
            if (stats != null && stats.nVisits > bestVisits) {
                bestVisits = stats.nVisits;
                best = entry.getKey();
            }
        }
        return best;
    }

    protected AbstractAction highestValuedAction() {
        AbstractAction best = null;
        double bestValue = Double.NEGATIVE_INFINITY;
        for (Map.Entry<AbstractAction, ActionStats> entry : actionValues.entrySet()) {
            ActionStats stats = entry.getValue();
            if (stats == null || stats.nVisits == 0) continue;
            double value = stats.totValue[decisionPlayer] / stats.nVisits;
            if (value > bestValue) {
                bestValue = value;
                best = entry.getKey();
            }
        }
        return best;
    }

    /**
     * Mean value of the move we would currently play. With normaliseRewards on (TAG's default) this sits in
     * [0, 1] and reads as a win rate, which is what BEHIND's threshold expects.
     */
    protected double valueOfMostVisitedAction() {
        AbstractAction best = mostVisitedAction();
        if (best == null) return Double.NaN;
        ActionStats stats = actionValues.get(best);
        if (stats == null || stats.nVisits == 0) return Double.NaN;
        return stats.totValue[decisionPlayer] / stats.nVisits;
    }

    /** Iterations attributable to the segment that just ran. Root visits track iterations one for one. */
    private int iterationsOfLastSegment() {
        return nVisits;
    }

    public boolean didStopEarly() {
        return lastSearchStoppedEarly;
    }

    public int getLastSearchIterations() {
        return lastSearchIterations;
    }
}
