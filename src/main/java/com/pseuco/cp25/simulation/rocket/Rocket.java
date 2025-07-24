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

import com.pseuco.cp25.simulation.common.Person;
import com.pseuco.cp25.simulation.common.Simulation;
import com.pseuco.cp25.simulation.rocket.Utils;
import com.pseuco.cp25.validator.*;


public class Rocket implements Simulation {
    private final Scenario scenario;
    private final int k, padding;
    private final List<Patch> patches = new ArrayList<>();
    private final Map<String,List<Statistics>> statistics = new HashMap<>();

    public Rocket(Scenario scenario, int padding, Validator validator)
            throws InsufficientPaddingException {
        this.scenario = scenario;
        this.padding  = padding;
        this.k        = calculateMaxK(padding,
                          scenario.getParameters().getInfectionRadius(),
                          scenario.getParameters().getIncubationTime());

        for (String q : scenario.getQueries().keySet()) {
            statistics.put(q, new ArrayList<>());
        }

        int pid = 0;
        var iter = Utils.getPatches(scenario);
        XY gridSize = scenario.getGridSize();
        while (iter.hasNext()) {
            Rectangle core = iter.next();
            Rectangle pad  = Utils.getPaddedRectangle(core, padding, gridSize);
            patches.add(new Patch(pid++, k, core, pad, scenario, validator));
        }

        List<Person> allPeople = new ArrayList<>();
        for (PersonInfo info : scenario.getPopulation()) {
            allPeople.add(new Person(allPeople.size(), null, scenario.getParameters(), info));
        }

        for (Patch P : patches) {
            List<Patch> inc = new ArrayList<>();
            for (Patch Q : patches) if (Q != P) {
                if (P.paddedRect.overlaps(Q.realRect)) {
                    Rectangle shared = P.paddedRect.intersect(Q.realRect);
                    if (com.pseuco.cp25.simulation.common.Utils.mayPropagateFrom(scenario, shared, P.realRect)) {
                        inc.add(Q);
                    }
                }
            }
            P.setup(allPeople, inc);
        }
    }

    @Override
    public void run() {
        ExecutorService ex = Executors.newFixedThreadPool(patches.size());
        try {
            List<Future<?>> fut = new ArrayList<>();
            for (Patch p : patches) fut.add(ex.submit(p));
            for (Future<?> f : fut) f.get();
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            ex.shutdown();
        }
    }

    @Override
    public Output getOutput() {
        int T = scenario.getTicks() + 1;
        List<TraceEntry> trace = new ArrayList<>();
        Map<String,Integer> idx = new HashMap<>();
        var ref = scenario.getPopulation();
        for (int i = 0; i < ref.size(); i++) idx.put(ref.get(i).getName(), i);

        for (int t = 0; t < T; t++) {
            List<PersonInfo> merged = new ArrayList<>();
            for (Patch p : patches) {
                if (t < p.traceEntries.size()) {
                    merged.addAll(p.traceEntries.get(t).getPopulation());
                }
            }
            merged.sort(Comparator.comparingInt(p -> idx.get(p.getName())));
            trace.add(new TraceEntry(merged));
        }

        for (String key : statistics.keySet()) {
            List<Statistics> merged = new ArrayList<>();
            for (int t = 0; t < T; t++) {
                long s=0,i=0,x=0,r=0;
                for (Patch p : patches) {
                    var lst = p.localStatistics.get(key);
                    if (t < lst.size()) {
                        Statistics st = lst.get(t);
                        s += st.getSusceptible();
                        i += st.getInfected();
                        x += st.getInfectious();
                        r += st.getRecovered();
                    }
                }
                merged.add(new Statistics(s,i,x,r));
            }
            statistics.put(key, merged);
        }

        return new Output(scenario, trace, statistics);
    }

    private int calculateMaxK(int padding, int radius, int incubation)
            throws InsufficientPaddingException {
        for (int k = padding; k >= 1; k--) {
            int infSteps = ((k - 1) / incubation + 1);
            int spread   = 2*k + infSteps*radius;
            if (spread <= padding) return k;
        }
        throw new InsufficientPaddingException(padding);
    }
}
