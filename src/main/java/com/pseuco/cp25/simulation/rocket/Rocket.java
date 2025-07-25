package com.pseuco.cp25.simulation.rocket;

import java.io.EOFException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

import com.pseuco.cp25.model.InfectionState;
import com.pseuco.cp25.model.Output;
import com.pseuco.cp25.model.Parameters;
import com.pseuco.cp25.model.Partition;
import com.pseuco.cp25.model.PersonInfo;
import com.pseuco.cp25.model.Query;
import com.pseuco.cp25.model.Rectangle;
import com.pseuco.cp25.model.Scenario;
import com.pseuco.cp25.model.Statistics;
import com.pseuco.cp25.model.TraceEntry;
import com.pseuco.cp25.model.XY;

import com.pseuco.cp25.simulation.common.Context;
import com.pseuco.cp25.simulation.common.Person;
import com.pseuco.cp25.simulation.common.Simulation;
import com.pseuco.cp25.simulation.rocket.Utils;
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
    private final int k, padding;
    private final List<Patch> patches = new ArrayList<>();
    private final Map<String, List<Statistics>> statistics = new HashMap<>();

    public Rocket(Scenario scenario, int padding, Validator validator) throws InsufficientPaddingException {
        this.scenario = scenario;
        this.padding  = padding;
        this.k = calculateMaxK( padding, scenario.getParameters().getInfectionRadius(), scenario.getParameters().getIncubationTime()
        );

        for (String q : scenario.getQueries().keySet()) {
            statistics.put(q, new ArrayList<>());
        }

        int patchId = 0;
        var patchesIterator = Utils.getPatches(scenario);
        XY gridSize = scenario.getGridSize();
        while (patchesIterator.hasNext()) {
            Rectangle realRect    = patchesIterator.next();
            Rectangle paddedRect  = Utils.getPaddedRectangle(realRect, padding, gridSize);
            patches.add(new Patch(patchId++, k, realRect, paddedRect, scenario, validator));
        }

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
                if (patch.paddedRect.overlaps(otherPatch.realRect)) {
                    Rectangle shared = patch.paddedRect.intersect(otherPatch.realRect);
                    if (com.pseuco.cp25.simulation.common.Utils
                            .mayPropagateFrom(scenario, shared, patch.realRect)) {
                        patchNeighbours.add(otherPatch);
                    }
                }
            }
            patch.setup(personList, patchNeighbours);
        }
    }

    @Override
    public void run() {
        ExecutorService executor = Executors.newFixedThreadPool(patches.size());
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (Patch p : patches) {
                futures.add(executor.submit(p));
            }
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
        // int ticks = Math.min(scenario.getTicks() + 1, patches.get(0).traceEntries.size());
        // if (ticks < scenario.getTicks() + 1) {
        //     System.out.printf("Patches have less traces than total ticks!!!\n");
        // }

        List<TraceEntry> trace = new ArrayList<>();
        Map<String, Integer> nameToIndex = new HashMap<>();
        var referenceList = scenario.getPopulation();
        for (int i = 0; i < referenceList.size(); i++) {
            nameToIndex.put(referenceList.get(i).getName(), i);
        }
        
        if (scenario.getTrace()) {
            for (int t = 0; t < scenario.getTicks() + 1; t++) {
                List<PersonInfo> tracePersons = new ArrayList<>();
                for (Patch patch : patches) {
                    tracePersons.addAll(patch.traceEntries.get(t).getPopulation());
                }
                tracePersons.sort(
                    Comparator.comparingInt(p -> nameToIndex.get(p.getName()))
                );
                Set<String> seenNames = new HashSet<>();
                boolean hasDuplicates = false;

                for (PersonInfo person : tracePersons) {
                    if (!seenNames.add(person.getName())) {
                        hasDuplicates = true;
                        break;
                    }
                }

                if (tracePersons.size() != scenario.getPopulation().size() || hasDuplicates) {
                    throw new RuntimeException("Duplicates or size mismatch!");
                }

                trace.add(new TraceEntry(tracePersons));
            }
        }

        for (String key : statistics.keySet()) {
            List<Statistics> merged = new ArrayList<>();
            for (int t = 0; t < scenario.getTicks() + 1; t++) {
                long sus = 0, inf = 0, ifs = 0, recov = 0;
                for (Patch patch : patches) {
                    List<Statistics> localStats = patch.localStatistics.get(key);
                    if (t < localStats.size()) {
                        Statistics st = localStats.get(t);
                        sus   += st.getSusceptible();
                        inf   += st.getInfected();
                        ifs   += st.getInfectious();
                        recov += st.getRecovered();
                    }
                }
                merged.add(new Statistics(sus, inf, ifs, recov));
            }
            statistics.put(key, merged);
        }

        return new Output(scenario, trace, statistics);
    }

    private int calculateMaxK(int padding, int radius, int incubation)
            throws InsufficientPaddingException {
        for (int k = padding; k >= 1; k--) {
            int infSteps = ((k - 1) / incubation + 1);
            int spread   = 2 * k + infSteps * radius;
            if (spread <= padding) {
                return k;
            }
        }
        throw new InsufficientPaddingException(padding);
    }
}