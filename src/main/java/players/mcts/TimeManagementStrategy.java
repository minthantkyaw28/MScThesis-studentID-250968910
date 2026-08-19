package players.mcts;

/**
 * The time-management strategies of Baier and Winands, "Time Management for Monte Carlo Tree Search",
 * IEEE TCIAIG 8(3), 2016 -- the domain-independent subset (the Go-specific KAPPA family is excluded).
 * <p>
 * EXP_MOVES is the baseline: each move receives (remaining game budget / expected remaining moves).
 * Every other strategy is a modification of that, either semi-dynamic (decided before the search starts,
 * handled in {@link TimeManagedMCTSPlayer}) or dynamic (decided while the search runs, handled in
 * {@link TimeManagedTreeNode}).
 */
public enum TimeManagementStrategy {

    /** Baseline. budget = bank / expectedRemainingMoves. */
    EXP_MOVES(false),

    /** Semi-dynamic. Multiply every move's budget by fOpening (> 1), which front-loads the game. */
    OPEN(false),

    /** Semi-dynamic. Multiply by a Gaussian bell over the move number: 1 + a*exp(-(m-b)^2 / 2c^2). */
    MID(false),

    /** Dynamic. If the root's best move has a win rate below vBehind, search on for fBehind * timeUsed. */
    BEHIND(true),
    /** BEHIND, repeated up to lBehind times. */
    BEHIND_L(true),

    /** Dynamic. If the most-visited move is not the highest-valued one, search on for fUnstable * timeUsed. */
    UNST(true),
    /** UNST, repeated up to lUnstable times. */
    UNST_L(true),

    /** Dynamic. If the top two moves' relative visit difference is below dClose, search on for fClose * timeUsed. */
    CLOSE(true),
    /** CLOSE, repeated up to lClose times. */
    CLOSE_L(true),

    /** Dynamic. Safe early stop (pEarlyStop = 1, fEarlyStop = 1). No redistribution. */
    STOP_A(true),
    /** Dynamic. Safe early stop plus redistribution of the saved time towards the opening. */
    STOP_B(true),
    /** Dynamic. Relaxed early stop (pEarlyStop < 1) plus redistribution. The paper's strongest strategy. */
    STOP(true);

    /** True if the strategy changes what happens inside the search loop (needs {@link TimeManagedTreeNode}). */
    public final boolean dynamic;

    TimeManagementStrategy(boolean dynamic) {
        this.dynamic = dynamic;
    }

    /** True for the three early-stopping variants, which terminate a search before its budget is spent. */
    public boolean isEarlyStop() {
        return this == STOP_A || this == STOP_B || this == STOP;
    }

    /** True for the three "keep searching" families, including their looping variants. */
    public boolean isExtension() {
        return this == BEHIND || this == BEHIND_L
                || this == UNST || this == UNST_L
                || this == CLOSE || this == CLOSE_L;
    }
}
