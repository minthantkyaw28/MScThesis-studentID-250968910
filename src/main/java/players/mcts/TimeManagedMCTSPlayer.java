package players.mcts;

import core.AbstractGameState;
import core.actions.AbstractAction;
import players.PlayerConstants;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * MCTS with a sudden-death time budget for the WHOLE game, divided across moves according to one of the
 * strategies of Baier and Winands (2016).
 * <p>
 * TAG's native budget is per decision. This class adds the layer the paper needs: a bank that is reset at the
 * start of each game and spent down move by move. Before each search it computes this move's share and calls
 * {@link #setBudget(int)}; after the search it subtracts what was <i>actually</i> used, which matters because
 * the dynamic strategies deliberately spend more or less than planned.
 * <p>
 * Semi-dynamic strategies (OPEN, MID, and the redistribution part of the STOP family) are applied here.
 * Dynamic strategies (BEHIND, UNST, CLOSE, STOP) live in {@link TimeManagedTreeNode}.
 */
public class TimeManagedMCTSPlayer extends MCTSPlayer {

    /** Budget left for the rest of this game, in the units of budgetType. */
    protected double bankRemaining;
    /** How many decisions this player has already made in this game. */
    protected int myMovesMade;
    /** Optional learned mapping: index = moves already made by me, value = expected moves I have left. */
    protected double[] moveEstimatorTable;
    /** Total budget actually consumed this game, for diagnostics. */
    protected double bankSpent;

    /** So a misconfigured run announces itself once, rather than silently behaving like the baseline. */
    private static final Set<String> ANNOUNCED = ConcurrentHashMap.newKeySet();

    public TimeManagedMCTSPlayer() {
        this(new TimeManagedMCTSParams());
    }

    /**
     * MCTSParams (not the subclass) is the required signature: MCTSParams.instantiate() looks the constructor
     * up reflectively with getConstructor(MCTSParams.class).
     */
    public TimeManagedMCTSPlayer(MCTSParams params) {
        super(params, "TimeManagedMCTS");
        if (!(params instanceof TimeManagedMCTSParams))
            throw new IllegalArgumentException(
                    "TimeManagedMCTSPlayer needs TimeManagedMCTSParams, got " + params.getClass().getName()
                            + ". Set \"class\" : \"players.mcts.TimeManagedMCTSParams\" in the agent JSON.");
        if (params.reuseTree)
            throw new IllegalArgumentException(
                    "reuseTree must be false: the bank is debited from each fresh root's own totals, and a "
                            + "carried-over tree would make that accounting wrong.");
        loadMoveEstimator();
        announce();
    }

    public TimeManagedMCTSPlayer(MCTSParams params, String name) {
        super(params, name);
        loadMoveEstimator();
        announce();
    }

    public TimeManagedMCTSParams tmParams() {
        return (TimeManagedMCTSParams) parameters;
    }

    private void announce() {
        TimeManagedMCTSParams p = tmParams();
        String key = p.timeManagement + "|" + p.gameBudget + "|" + p.budgetType;
        if (ANNOUNCED.add(key))
            System.out.printf("[TimeManagement] strategy=%s  bank=%d %s  selectionPolicy=%s  reuseTree=%s%n",
                    p.timeManagement, p.gameBudget, p.budgetType, p.selectionPolicy, p.reuseTree);
    }

    // -------------------------------------------------------------------------------------------------
    // Per-game bank
    // -------------------------------------------------------------------------------------------------

    @Override
    public void initializePlayer(AbstractGameState state) {
        super.initializePlayer(state);
        bankRemaining = tmParams().gameBudget;
        bankSpent = 0.0;
        myMovesMade = 0;
    }

    @Override
    public AbstractAction _getAction(AbstractGameState gameState, List<AbstractAction> actions) {
        // A forced move costs nothing and must not consume the bank.
        if (actions.size() == 1)
            return actions.get(0);

        int planned = plannedBudgetForThisMove(gameState);
        setBudget(planned);

        AbstractAction chosen = super._getAction(gameState, actions);
        // A fresh root is built for every decision (reuseTree is false), so the root's own totals describe
        // this search and this search only. Do not diff against the previous move: that root is gone.
        double used = budgetConsumedSoFar();

        // Decrement by ACTUAL, never planned: the dynamic strategies exist precisely to spend differently.
        bankRemaining -= used;
        bankSpent += used;
        if (bankRemaining < 0) bankRemaining = 0;
        myMovesMade++;
        return chosen;
    }

    /**
     * This move's budget: the flat EXP-MOVES share, multiplied by whatever the active semi-dynamic strategy
     * asks for, then clamped so it can never overdraw the bank.
     */
    protected int plannedBudgetForThisMove(AbstractGameState gameState) {
        TimeManagedMCTSParams p = tmParams();
        double share = bankRemaining / expectedRemainingMoves();
        share *= semiDynamicMultiplier(gameState);

        // Sudden death: overrunning the bank is a loss, so the plan is capped by what is left.
        double capped = Math.min(share, bankRemaining);
        int result = (int) Math.round(capped);
        return Math.max(p.minMoveBudget, result);
    }

    /**
     * The multiplier applied before the search starts.
     * OPEN scales every move equally, which front-loads the game on its own: spending more early leaves a
     * smaller bank to divide later. MID adds a Gaussian bump around move midB. The STOP family uses
     * fEarlyStop to push the time its early stopping saves back towards the opening.
     */
    protected double semiDynamicMultiplier(AbstractGameState gameState) {
        TimeManagedMCTSParams p = tmParams();
        switch (p.timeManagement) {
            case OPEN:
                return p.fOpening;
            case MID: {
                // The paper indexes the bell by move number in plies, so scale up from our own move count.
                double m = myMovesMade * (double) gameState.getNPlayers();
                double c = Math.max(1e-6, p.midC);
                return 1.0 + p.midA * Math.exp(-((m - p.midB) * (m - p.midB)) / (2 * c * c));
            }
            case STOP_A:
            case STOP_B:
            case STOP:
                return p.fEarlyStop;
            default:
                return 1.0;
        }
    }

    // -------------------------------------------------------------------------------------------------
    // EXP-MOVES estimator
    // -------------------------------------------------------------------------------------------------

    /**
     * Expected number of decisions this player still has to make. Uses the table learned from self-play if
     * one was supplied, otherwise a linear fallback from the mean game length.
     */
    protected double expectedRemainingMoves() {
        TimeManagedMCTSParams p = tmParams();
        if (moveEstimatorTable != null && moveEstimatorTable.length > 0) {
            int idx = Math.min(myMovesMade, moveEstimatorTable.length - 1);
            return Math.max(1.0, moveEstimatorTable[idx]);
        }
        // Fallback: mean total plies, minus the plies already played, shared between the players.
        int nPlayers = Math.max(1, root == null || root.state == null ? 2 : root.state.getNPlayers());
        double remainingPlies = p.avgGameLength - myMovesMade * (double) nPlayers;
        return Math.max(1.0, remainingPlies / nPlayers);
    }

    /** Loads "movesMade expectedRemaining" pairs, one per line. Blank lines and # comments are ignored. */
    private void loadMoveEstimator() {
        String file = tmParams().moveEstimatorFile;
        if (file == null || file.isEmpty()) return;
        List<Double> values = new ArrayList<>();
        try (BufferedReader in = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = in.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] parts = line.split("[\\s,]+");
                values.add(Double.parseDouble(parts[parts.length - 1]));
            }
        } catch (Exception e) {
            System.out.println("[TimeManagement] could not read moveEstimatorFile '" + file
                    + "' (" + e.getMessage() + "); falling back to avgGameLength=" + tmParams().avgGameLength);
            return;
        }
        moveEstimatorTable = new double[values.size()];
        for (int i = 0; i < values.size(); i++) moveEstimatorTable[i] = values.get(i);
        System.out.println("[TimeManagement] loaded move estimator with " + values.size() + " entries from " + file);
    }

    // -------------------------------------------------------------------------------------------------
    // Plumbing
    // -------------------------------------------------------------------------------------------------

    /** What the search just consumed, in the units of budgetType. */
    protected double budgetConsumedSoFar() {
        if (root == null) return 0.0;
        if (tmParams().budgetType == PlayerConstants.BUDGET_TIME)
            return root.timeTaken + root.initialisationTimeTaken;
        // With reuseTree false the root is rebuilt each move, so its visit count is this search's iterations.
        return root.getVisits();
    }

    @Override
    protected Supplier<? extends SingleTreeNode> getFactory() {
        MCTSEnums.OpponentTreePolicy otp = getParameters().opponentTreePolicy;
        boolean needsSpecialNode = otp == MCTSEnums.OpponentTreePolicy.OMA
                || otp == MCTSEnums.OpponentTreePolicy.OMA_All
                || otp == MCTSEnums.OpponentTreePolicy.MCGS
                || otp == MCTSEnums.OpponentTreePolicy.MCGSSelfOnly;
        if (needsSpecialNode) {
            if (tmParams().timeManagement.dynamic)
                throw new IllegalStateException("Dynamic time management (" + tmParams().timeManagement
                        + ") is not supported with opponentTreePolicy " + otp
                        + ", which requires its own node class.");
            return super.getFactory();
        }
        return TimeManagedTreeNode::new;
    }

    /**
     * Must be overridden. The tournament copies each agent before every game, and MCTSPlayer.copy() would
     * hand back a plain MCTSPlayer, silently discarding all time management and leaving the run looking
     * healthy while measuring nothing.
     */
    @Override
    public TimeManagedMCTSPlayer copy() {
        TimeManagedMCTSPlayer copy = new TimeManagedMCTSPlayer((MCTSParams) getParameters().copy(), toString());
        if (getForwardModel() != null)
            copy.setForwardModel(getForwardModel());
        return copy;
    }

    public double getBankRemaining() {
        return bankRemaining;
    }

    public double getBankSpent() {
        return bankSpent;
    }

    public int getMyMovesMade() {
        return myMovesMade;
    }
}
