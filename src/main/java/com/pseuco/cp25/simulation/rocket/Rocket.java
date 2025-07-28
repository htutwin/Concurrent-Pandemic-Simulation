package com.pseuco.cp25.simulation.rocket;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import com.pseuco.cp25.model.Output;
import com.pseuco.cp25.model.PersonInfo;
import com.pseuco.cp25.model.Rectangle;
import com.pseuco.cp25.model.Scenario;
import com.pseuco.cp25.model.Statistics;
import com.pseuco.cp25.model.TraceEntry;
import com.pseuco.cp25.model.XY;

import com.pseuco.cp25.simulation.common.Person;
import com.pseuco.cp25.simulation.common.Simulation;
import com.pseuco.cp25.validator.InsufficientPaddingException;
import com.pseuco.cp25.validator.Validator;

/**
 * Your implementation shall go into this class.
 *
 * <p>
 * This class has to implement the <em>Simulation</em> interface.
 * </p>
 */
public class Rocket implements Simulation {
    private final Scenario scenario;
    private final Validator validator;
    private final int k, padding;
    private final List<Patch> patches = new ArrayList<>();
    private final Map<String, List<Statistics>> statistics = new HashMap<>();

    public Rocket(Scenario scenario, int padding, Validator validator) throws InsufficientPaddingException {
        this.scenario = scenario;
        this.padding = padding;
        this.validator = validator;
        this.k = calculateMaxK(padding,
            scenario.getParameters().getInfectionRadius(), scenario.getParameters().getIncubationTime());
        initializeStatistics();
        initializePatches();
    }

    private void initializeStatistics() {
        for (String q : scenario.getQueries().keySet()) {
            statistics.put(q, new ArrayList<>());
        }
    }

    private void initializePatches() {
        // First we create patches and calculate correct padding for each
        int patchId = 0;
        var patchesIterator = Utils.getPatches(scenario);
        XY gridSize = scenario.getGridSize();
        while (patchesIterator.hasNext()) {
            Rectangle realRect = patchesIterator.next();
            Rectangle paddedRect = Utils.getPaddedRectangle(realRect, padding, gridSize);
            patches.add(new Patch(patchId++, k, realRect, paddedRect, scenario, validator));
        }

        // Create actual person instances based on simulation data with no context yet
        List<Person> personList = new ArrayList<>();
        for (PersonInfo info : scenario.getPopulation()) {
            personList.add(
                new Person(personList.size(), null, scenario.getParameters(), info)
            );
        }

        for (Patch patch : patches) {
            List<Patch> patchNeighbours = new ArrayList<>();
            for (Patch otherPatch : patches) {
                if (otherPatch == patch) continue;
                // If this and other patch are neighbours
                if (patch.getPaddedRect().overlaps(otherPatch.getRealRect())) {
                    // Find their overlap and check if anything from inside the other patch
                    // can reach inside our patch (so from shared to patch.getRealRect())
                    Rectangle shared = patch.getPaddedRect().intersect(otherPatch.getRealRect());
                    if (com.pseuco.cp25.simulation.common.Utils
                            .mayPropagateFrom(scenario, shared, patch.getRealRect())) {
                        // If so, they are neighbours and should communicate
                        patchNeighbours.add(otherPatch);
                    }
                }
            }
            // Set up the patch from the list of all people (filtered later) and neighbours
            patch.setup(personList, patchNeighbours);
        }
    }

    @Override
    public void run() {
        // Create a fixed thread pool to run all patches (as they extend Runnable)
        ExecutorService executor = Executors.newFixedThreadPool(patches.size());
        try {
            List<Future<?>> futures = new ArrayList<>();
            // Run all patches asynchronously
            for (Patch p : patches) {
                futures.add(executor.submit(p));
            }

            // Wait for all patches to finish running
            for (Future<?> f : futures) {
                f.get();
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            executor.shutdown();
        }
    }

    @Override
    public Output getOutput() {
        List<TraceEntry> trace = new ArrayList<>();
        // Build a reference list to sort people in the same order they were in the population
        Map<String, Integer> nameToIndex = new HashMap<>();
        var referenceList = scenario.getPopulation();
        for (int i = 0; i < referenceList.size(); i++) {
            nameToIndex.put(referenceList.get(i).getName(), i);
        }
        
        if (scenario.getTrace()) {
            // Collect local traces from all patches and merge them together 
            for (int t = 0; t < scenario.getTicks() + 1; t++) {
                List<PersonInfo> tracePersons = new ArrayList<>();
                for (Patch patch : patches) {
                    tracePersons.addAll(patch.getTraceEntries().get(t).getPopulation());
                }
                tracePersons.sort(
                    Comparator.comparingInt(p -> nameToIndex.get(p.getName()))
                );

                trace.add(new TraceEntry(tracePersons));
            }
        }

        // Collect and merge statistics from all patches
        for (String key : statistics.keySet()) {
            List<Statistics> merged = new ArrayList<>();
            for (int t = 0; t < scenario.getTicks() + 1; t++) {
                long sus = 0, inf = 0, ifs = 0, recov = 0;
                for (Patch patch : patches) {
                    List<Statistics> localStats = patch.getStatistics().get(key);
                    if (t < localStats.size()) {
                        Statistics st = localStats.get(t);
                        sus += st.getSusceptible();
                        inf += st.getInfected();
                        ifs += st.getInfectious();
                        recov += st.getRecovered();
                    }
                }
                merged.add(new Statistics(sus, inf, ifs, recov));
            }
            statistics.put(key, merged);
        }

        return new Output(scenario, trace, statistics);
    }

    /* Use linear search to calculate max allowed K given padding */
    private int calculateMaxK(int padding, int radius, int incubation)
            throws InsufficientPaddingException {
        // K is at most padding (e.g. spread of 1 per tick)
        for (int k = padding; k >= 1; k--) {
            // Count down and stop as soon as our spread is less equal than padding
            int infSteps = ((k - 1) / incubation + 1);
            int spread = 2 * k + infSteps * radius;
            if (spread <= padding) {
                return k;
            }
        }
        throw new InsufficientPaddingException(padding);
    }
}