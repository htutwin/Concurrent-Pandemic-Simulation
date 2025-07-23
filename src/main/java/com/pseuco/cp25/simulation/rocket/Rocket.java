package com.pseuco.cp25.simulation.rocket;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
    private final List<Patch> patches;
    private final Map<String, List<Statistics>> statistics = new HashMap<>();


    public Rocket(Scenario scenario, int padding, Validator validator) throws InsufficientPaddingException {
        this.scenario = scenario;

        this.k = calculateMaxK(padding, scenario.getParameters().getInfectionRadius(), scenario.getParameters().getIncubationTime());
        this.padding = padding;
        System.out.printf("[Start]\nPadding: %d, K: {%d}\nGrid: %s\n\n", padding, k, scenario.getGrid());

        // RECT IS EXCLUSIVE, e.g. bottom right is topLeft + size, so one cell more
        
        // Create patches
        XY gridSize = scenario.getGridSize();
        var patchesIterator = Utils.getPatches(scenario);
        int patchId = 0;
        patches = new ArrayList<>();

        while (patchesIterator.hasNext()) {
            Rectangle realRect = patchesIterator.next();
            Rectangle paddedRect = Utils.getPaddedRectangle(realRect, padding, gridSize);
            Patch patch = new Patch(patchId++, k, realRect, paddedRect, scenario, validator);
            
            System.out.printf("[Patch %d]: Real: %s, Padded: %s\n", patchId - 1, realRect, paddedRect);
            
            patches.add(patch);
        }

        // Create people
        int personId = 0;
        List<Person> personList = new ArrayList<>();
        for (PersonInfo info : scenario.getPopulation()) {
            Person person = new Person(personId++, null, scenario.getParameters(), info);
            personList.add(person);
        }

        // Setup patch neighbours and people
        for (Patch patch : patches) {
            List<Person> patchPeople = new ArrayList<>();
            for (Person person : personList) {
                if (patch.paddedRect.contains(person.getPosition())) {
                    patchPeople.add(person);
                }
            }

            // Setup neighbours
            List<Patch> patchNeighbours = new ArrayList<>();
            for (Patch otherPatch : patches) {
                if (patch == otherPatch) continue;
                if (patch.paddedRect.overlaps(otherPatch.realRect)) {
                    // Check propagation
                    Rectangle rectInsideOther = patch.paddedRect.intersect(otherPatch.realRect);
                    if (com.pseuco.cp25.simulation.common.Utils.mayPropagateFrom(scenario, rectInsideOther, patch.realRect)) {
                        // System.out.println(otherPatch);
                        patchNeighbours.add(otherPatch);
                    } else {
                        System.out.printf("Can't propagate from patch %d to inside of %d\n", otherPatch.patchId, patch.patchId);
                    }
                }
            }
            
            patch.Setup(patchPeople, patchNeighbours);

            System.out.printf("Added %d people, %d neighbours to patch %d\n", patchPeople.size(), patchNeighbours.size(), patch.patchId);
        }

        // for (Patch patch : patches) {
        //     patch.connectNeighbours();
        // }
    }

    // private void extendStatistics(List<PersonInfo> tracePersons) {
    //     for (Map.Entry<String, Query> entry : this.scenario.getQueries().entrySet()) {
    //         final Query query = entry.getValue();
    //         this.statistics.get(entry.getKey()).add(new Statistics(
    //                 tracePersons.stream().filter(
    //                         p -> p.getInfectionState().getState() == InfectionState.State.SUSCEPTIBLE
    //                         && query.getArea().contains(p.getPosition())
    //                 ).count(),
    //                 tracePersons.stream().filter(
    //                         p -> p.getInfectionState().getState() == InfectionState.State.INFECTED
    //                         && query.getArea().contains(p.getPosition())
    //                 ).count(),
    //                 tracePersons.stream().filter(
    //                         p -> p.getInfectionState().getState() == InfectionState.State.INFECTIOUS
    //                         && query.getArea().contains(p.getPosition())
    //                 ).count(),
    //                 tracePersons.stream().filter(
    //                         p -> p.getInfectionState().getState() == InfectionState.State.RECOVERED
    //                         && query.getArea().contains(p.getPosition())
    //                 ).count()
    //         ));
    //     }
    // }

    @Override
    public void run() {
        ExecutorService executor = Executors.newFixedThreadPool(patches.size());
        List<Future<?>> futures = new ArrayList<>();
        for (Patch p : patches)
            futures.add(executor.submit(p));
        for (Future<?> f : futures) {
            try {
                f.get();
            } catch (Exception e) {
                e.printStackTrace();
                throw new RuntimeException("Patch failed", e);
            }
        }
        executor.shutdown();
        // System.out.printf("[Run] Running sychronously!\n");
        // for (Patch patch : patches) {
            // patch.run();
        // }
        System.out.printf("[Done] All patches done!\n");
    }

    @Override
    public Output getOutput() {
        // We also count tick zero
        int ticks = Math.min(scenario.getTicks() + 1, patches.get(0).traceEntries.size());
        if (ticks < scenario.getTicks() + 1)
            System.out.printf("Patches have less traces than total ticks!!!\n");

        Map<String, Integer> nameToIndex = new HashMap<>();
        var referenceList = scenario.getPopulation();
        for (int j = 0; j < referenceList.size(); j++) {
            nameToIndex.put(referenceList.get(j).getName(), j);
        }

        List<TraceEntry> trace = new ArrayList<>();
        for (int i = 0; i < scenario.getTicks() + 1; i++) {
            if (i < patches.get(0).traceEntries.size()) {
                List<PersonInfo> tracePersons = new ArrayList<>();
                for (Patch p : patches) {
                    tracePersons.addAll(p.traceEntries.get(i).getPopulation());
                }
                // tracePersons.addAll(patches.get(0).traceEntries.get(i).getPopulation());

                tracePersons.sort(Comparator.comparingInt(p -> nameToIndex.get(p.getName())));
                trace.add(new TraceEntry(tracePersons));
            }
            
            for (String key : scenario.getQueries().keySet()) {
                List<Statistics> merged = new ArrayList<>();

                for (int t = 0; t <= scenario.getTicks(); t++) {
                    long sus = 0, inf = 0, ifs = 0, recov = 0;
                    for (Patch patch : patches) {
                        List<Statistics> localStats = patch.localStatistics.get(key);
                        if (t < localStats.size()) {
                            Statistics stats = localStats.get(t);
                            sus += stats.getSusceptible();
                            inf += stats.getInfected();
                            ifs += stats.getInfectious();
                            recov += stats.getRecovered();
                        }
                    }
                    merged.add(new Statistics(sus, inf, ifs, recov));
                }
                statistics.put(key, merged);
            }
        }
        return new Output(scenario, trace, statistics);
    }

    private int calculateMaxK(int padding, int infectionRadius, int incubationTime)
            throws InsufficientPaddingException {
        for (int k = padding; k >= 1; k--) {
            int totalSpread = 2 * k + ((k - 1) / incubationTime + 1) * infectionRadius;
            if (totalSpread <= padding)
                return k;
        }
        throw new InsufficientPaddingException(padding);
    }
}