package com.mad.edt.colleague.chat;

import com.google.gson.JsonObject;
import com.mad.edt.colleague.settings.AgentConfig;

/**
 * One description of the current chat state, shared by the workbench tab and
 * the web page. The page gets it twice: inside {@code ready} when it opens and
 * as a {@code state} event whenever the mode, the picked profile or the
 * settings file moves. A browser reload re-reads it, so the page never has to
 * remember on its own which profile answers or which limits are in force.
 *
 * <p>Every field is always present - an unpicked profile is the empty name the
 * built-in colleague is picked by, a workspace without a settings file says so
 * instead of naming a path - because the page renders the payload as-is.</p>
 */
public final class PageStateEvents {

    /** payload fields the page reads out of the state */
    private static final String MODE = "mode";
    private static final String ON = "on";
    private static final String PROFILE = "profile";
    private static final String MODEL = "model";
    private static final String LIMITS = "limits";
    private static final String CONFIG_FILE = "config-file";
    private static final String CONFIG_FOUND = "config-found";
    private static final String TRANSPORT = "transport";

    /** no profile picked: the built-in colleague answers under its empty name */
    private static final String NO_PROFILE = "";

    private PageStateEvents() {
    }

    /**
     * Assembles one state payload.
     *
     * @param theMode wire name of the current chat mode
     * @param theOn {@code true} while the agent side of the mode switch is on
     * @param theProfile picked profile name, {@code null} or empty for the
     *            built-in colleague
     * @param theModel model the chat runs under, may be empty when the
     *            provider default is used
     * @param theConfig current limits snapshot, {@code null} for the shipped
     *            defaults
     * @param theTransport who receives this state: {@code web} for the browser
     *            page, {@code embedded} for the workbench tab
     * @return a payload carrying mode, switch, profile, model, limits, the
     *         settings file and the transport
     */
    public static JsonObject build(final String theMode, final boolean theOn,
        final String theProfile, final String theModel, final AgentConfig theConfig,
        final String theTransport) {
        final JsonObject payload = new JsonObject();
        payload.addProperty(MODE, theMode == null ? "" : theMode);
        payload.addProperty(ON, theOn);
        payload.addProperty(PROFILE, theProfile == null ? NO_PROFILE : theProfile);
        payload.addProperty(MODEL, theModel == null ? NO_PROFILE : theModel);
        final AgentConfig config = theConfig == null ? AgentConfig.defaults() : theConfig;
        payload.add(LIMITS, limitsOf(config));
        payload.addProperty(CONFIG_FOUND, config.loaded());
        payload.addProperty(CONFIG_FILE,
            config.loaded() && config.file() != null ? config.file().toString() : NO_PROFILE);
        payload.addProperty(TRANSPORT, theTransport == null ? NO_PROFILE : theTransport);
        return payload;
    }

    /**
     * Puts every threshold the agent honours under the same key the settings
     * file uses, so the page shows what the user can actually edit.
     *
     * @param theConfig limits snapshot to read
     * @return an object with all five thresholds, defaults included
     */
    private static JsonObject limitsOf(final AgentConfig theConfig) {
        final JsonObject limits = new JsonObject();
        limits.addProperty(AgentConfig.keyMaxSteps(), theConfig.maxSteps());
        limits.addProperty(AgentConfig.keyToolResultChars(), theConfig.toolResultChars());
        limits.addProperty(AgentConfig.keyRepeatCallLimit(), theConfig.repeatCallLimit());
        limits.addProperty(AgentConfig.keyRepeatAnswerLimit(), theConfig.repeatAnswerLimit());
        limits.addProperty(AgentConfig.keyIdleRoundsLimit(), theConfig.idleRoundsLimit());
        return limits;
    }
}
