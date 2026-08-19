package games.connect4;

import core.AbstractParameters;
import evaluation.optimisation.TunableParameters;
import games.GameType;

import java.util.*;

public class Connect4GameParameters extends TunableParameters {


    public int gridSize = 8;
    // Width and height default to -1, meaning "square board of gridSize", which preserves the original
    // behaviour. Set them to get a non-square board; the standard Connect-4 of the literature is 7 x 6.
    public int gridWidth = -1;
    public int gridHeight = -1;
    public int winCount = 4;

    public Connect4GameParameters() {
        addTunableParameter("gridSize", 8, Arrays.asList(6, 8, 10, 12));
        addTunableParameter("gridWidth", -1, Arrays.asList(-1, 6, 7, 8, 10));
        addTunableParameter("gridHeight", -1, Arrays.asList(-1, 5, 6, 7, 8));
        addTunableParameter("winCount", 4, Arrays.asList(3, 4, 5, 6));
        _reset();
    }

    @Override
    public void _reset() {
        gridSize = (int) getParameterValue("gridSize");
        gridWidth = (int) getParameterValue("gridWidth");
        gridHeight = (int) getParameterValue("gridHeight");
        winCount = (int) getParameterValue("winCount");
    }

    /** Number of columns. Falls back to the square gridSize when gridWidth is unset. */
    public int getGridWidth() {
        return gridWidth > 0 ? gridWidth : gridSize;
    }

    /** Number of rows. Falls back to the square gridSize when gridHeight is unset. */
    public int getGridHeight() {
        return gridHeight > 0 ? gridHeight : gridSize;
    }

    @Override
    protected AbstractParameters _copy() {
        Connect4GameParameters gp = new Connect4GameParameters();
        gp.gridSize = gridSize;
        gp.gridWidth = gridWidth;
        gp.gridHeight = gridHeight;
        gp.winCount = winCount;
        return gp;
    }

    @Override
    public boolean _equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        if (!super.equals(o)) return false;
        Connect4GameParameters that = (Connect4GameParameters) o;
        return gridSize == that.gridSize && winCount == that.winCount
                && gridWidth == that.gridWidth && gridHeight == that.gridHeight;
    }

    @Override
    public int hashCode() {
        return Objects.hash(super.hashCode(), gridSize, gridWidth, gridHeight, winCount);
    }

    @Override
    public Object instantiate() {
        return GameType.Connect4.createGameInstance(2, this);
    }


}
