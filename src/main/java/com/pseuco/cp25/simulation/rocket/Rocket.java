package com.pseuco.cp25.simulation.rocket;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.pseuco.cp25.model.Output;
import com.pseuco.cp25.model.PersonInfo;
import com.pseuco.cp25.model.Query;
import com.pseuco.cp25.model.Rectangle;
import com.pseuco.cp25.model.Scenario;
import com.pseuco.cp25.model.Statistics;
import com.pseuco.cp25.model.TraceEntry;
import com.pseuco.cp25.model.XY;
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
        System.out.printf("[Start]\nPadding: %d, K: {%d}\nGrid: %s\n\n",
            padding, k, scenario.getGrid());

        XY gridSize = scenario.getGridSize();
        var iter = Utils.getPatches(scenario);
        int patchId = 0;
        patches = new ArrayList<>();
        while (iter.hasNext()) {
            Rectangle realRect = iter.next();
            Rectangle paddedRect = Utils.getPaddedRectangle(realRect, padding, gridSize);
            patches.add(new Patch(patchId++, k, realRect, paddedRect, scenario, validator));
            System.out.printf("[Patch %d]: Real: %s, Padded: %s\n",
                patchId - 1, realRect, paddedRect);
        }

        int numPatches = patches.size();
        Patch.BARRIER = new CyclicBarrier(numPatches);
        Patch.SHARED_SNAPSHOTS = new Patch.Snapshot[numPatches];

        int personId = 0;
        List<com.pseuco.cp25.simulation.common.Person> allPeople = new ArrayList<>();
        for (PersonInfo info : scenario.getPopulation()) {
            allPeople.add(new com.pseuco.cp25.simulation.common.Person(
                personId++, null, scenario.getParameters(), info
            ));
        }

        for (Patch patch : patches) {
            List<com.pseuco.cp25.simulation.common.Person> ppl = new ArrayList<>();
            for (com.pseuco.cp25.simulation.common.Person p : allPeople) {
                if (patch.paddedRect.contains(p.getPosition())) {
                    ppl.add(p);
                }
            }

            List<Patch> neigh = new ArrayList<>();
            for (Patch other : patches) {
                if (other == patch) continue;
                if (patch.paddedRect.overlaps(other.realRect)) {
                    Rectangle overlap = patch.paddedRect.intersect(other.realRect);
                    if (com.pseuco.cp25.simulation.common.Utils
                            .mayPropagateFrom(scenario, overlap, patch.realRect)) {
                        neigh.add(other);
                    } else {
                        System.out.printf(
                            "Can't propagate from patch %d to inside of %d\n",
                            other.patchId, patch.patchId
                        );
                    }
                }
            }

            patch.Setup(ppl, neigh);
            System.out.printf(
                "Added %d people, %d neighbours to patch %d\n",
                ppl.size(), neigh.size(), patch.patchId
            );
        }
    }

    @Override
    public void run() {
        ExecutorService exec = Executors.newFixedThreadPool(patches.size());
        List<Future<?>> futures = new ArrayList<>();
        for (Patch p : patches) {
            futures.add(exec.submit(p));
        }
        for (Future<?> f : futures) {
            try {
                f.get();
            } catch (Exception e) {
                e.printStackTrace();
                throw new RuntimeException("Patch failed", e);
            }
        }
        exec.shutdown();
        System.out.printf("[Done] All patches done!\n");
    }

    @Override
    public Output getOutput() {
        int totalTicks = scenario.getTicks() + 1;
        int available = patches.get(0).traceEntries.size();
        int ticks = Math.min(totalTicks, available);
        if (available < totalTicks) {
            System.out.printf("Patches have less traces than total ticks!!!\n");
        }

        Map<String,Integer> nameToIndex = new HashMap<>();
        var refList = scenario.getPopulation();
        for (int i = 0; i < refList.size(); i++) {
            nameToIndex.put(refList.get(i).getName(), i);
        }

        List<TraceEntry> trace = new ArrayList<>();
        for (int t = 0; t < totalTicks; t++) {
            if (t < ticks) {
                List<PersonInfo> all = new ArrayList<>();
                for (Patch p : patches) {
                    all.addAll(p.traceEntries.get(t).getPopulation());
                }
                all.sort(Comparator.comparingInt(pi -> nameToIndex.get(pi.getName())));
                trace.add(new TraceEntry(all));
            }
        }

        for (String key : scenario.getQueries().keySet()) {
            List<Statistics> merged = new ArrayList<>();
            for (int t = 0; t < totalTicks; t++) {
                long s=0,i=0,inf=0,r=0;
                for (Patch p : patches) {
                    List<Statistics> local = p.localStatistics.get(key);
                    if (t < local.size()) {
                        Statistics st = local.get(t);
                        s   += st.getSusceptible();
                        i   += st.getInfected();
                        inf += st.getInfectious();
                        r   += st.getRecovered();
                    }
                }
                merged.add(new Statistics(s,i,inf,r));
            }
            statistics.put(key, merged);
        }

        return new Output(scenario, trace, statistics);
    }

    private int calculateMaxK(int padding, int infectionRadius, int incubationTime)
            throws InsufficientPaddingException {
        for (int k = padding; k >= 1; k--) {
            int spread = 2*k + ((k-1)/incubationTime + 1)*infectionRadius;
            if (spread <= padding) return k;
        }
        throw new InsufficientPaddingException(padding);
    }
}
