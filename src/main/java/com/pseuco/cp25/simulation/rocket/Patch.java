package com.pseuco.cp25.simulation.rocket;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.BrokenBarrierException;

import com.pseuco.cp25.model.PersonInfo;
import com.pseuco.cp25.model.Query;
import com.pseuco.cp25.model.Rectangle;
import com.pseuco.cp25.model.Scenario;
import com.pseuco.cp25.model.Statistics;
import com.pseuco.cp25.model.TraceEntry;
import com.pseuco.cp25.model.XY;
import com.pseuco.cp25.simulation.common.Context;
import com.pseuco.cp25.simulation.common.Person;
import com.pseuco.cp25.validator.Validator;

public class Patch implements Runnable, Context {

    public static CyclicBarrier BARRIER;
    public static Snapshot[] SHARED_SNAPSHOTS;

    public final class Snapshot {
        public final Person[] people;

        public Snapshot(List<Person> personList) {
            this.people = personList.stream().map(p -> p.clone(null)).toArray(Person[]::new);
        }
    }

    public final int patchId;

    public final Rectangle realRect;
    public final Rectangle paddedRect;
    private final int k;

    private final Scenario scenario;
    private final Validator validator;

    private List<Person> population;
    private List<Patch> neighbours;
    private int tick;
    private Snapshot ownSnapshot;

    public List<TraceEntry> traceEntries;
    public Map<String, List<Statistics>> localStatistics;

    public Patch(int patchId, int k, Rectangle realRect, Rectangle paddedRect, Scenario scenario, Validator validator) {
        this.patchId = patchId;
        this.k = k;
        this.realRect = realRect;
        this.paddedRect = paddedRect;
        this.scenario = scenario;
        this.validator = validator;
    }

    public void Setup(List<Person> pop, List<Patch> neigh) {
        // clone pop
        this.population = new ArrayList<>();
        for (Person p : pop) {
            this.population.add(p.clone(this));
        }
        this.neighbours = neigh;
        this.tick           = 0;
        this.traceEntries   = new ArrayList<>();
        this.localStatistics = new HashMap<>();
        for (String q : scenario.getQueries().keySet()) {
            this.localStatistics.put(q, new ArrayList<>());
        }
        
        saveTraceEntry();
    }

    private void takeSnapshot() {
        
        List<Person> inside = new ArrayList<>();
        for (Person p : population) {
            if (realRect.contains(p.getPosition())) {
                inside.add(p);
            }
        }
        ownSnapshot = new Snapshot(inside);
    }

    private void synchronizeSnapshot(Snapshot snap) {
        for (Person p : snap.people) {
            if (paddedRect.contains(p.getPosition())) {
                
                population.removeIf(x -> x.getId() == p.getId());
                
                population.add(p.clone(this));
            }
        }
    }

    private void pruneOutsidePadding() {
        population.removeIf(p -> !paddedRect.contains(p.getPosition()));
    }

    private void computeStatistics() {
        List<Person> inside = new ArrayList<>();
        for (Person p : population) {
            if (realRect.contains(p.getPosition())) {
                inside.add(p);
            }
        }
        for (Map.Entry<String,Query> e : scenario.getQueries().entrySet()) {
            String key = e.getKey();
            Query  q   = e.getValue();
            long s=0,i=0,inf=0,r=0;
            for (Person p : inside) {
                XY pos = p.getPosition();
                if (!q.getArea().contains(pos)) continue;
                if      (p.isSusceptible()) s++;
                else if (p.isInfected())    i++;
                else if (p.isInfectious())  inf++;
                else /*recovered*/          r++;
            }
            localStatistics.get(key).add(new Statistics(s,i,inf,r));
        }
    }

    private void saveTraceEntry() {
        if (scenario.getTrace()) {
            List<PersonInfo> infos = new ArrayList<>();
            for (Person p : population) {
                if (realRect.contains(p.getPosition())) {
                    infos.add(p.getInfo());
                }
            }
            traceEntries.add(new TraceEntry(infos));
        }
        computeStatistics();
    }

    @Override
    public Rectangle getGrid() {
        return scenario.getGrid();
    }

    @Override
    public List<Rectangle> getObstacles() {
        return scenario.getObstacles();
    }

    @Override
    public List<Person> getPopulation() {
        return population;
    }

    @Override
    public void run() {

        Map<String,Integer> nameToIdx = new HashMap<>();
        var refList = scenario.getPopulation();
        for (int i = 0; i < refList.size(); i++) {
            nameToIdx.put(refList.get(i).getName(), i);
        }

        while (tick < scenario.getTicks()) {
            validator.onPatchTick(tick, patchId);

            
            population.sort(Comparator.comparingInt(p -> nameToIdx.get(p.getName())));
            for (Person p : population) {
                validator.onPersonTick(tick, patchId, p.getId());
                p.tick();
            }

            // bust ghosts
            for (Person p : population) {
                p.bustGhost();
            }

            
            int n = population.size();
            for (int i = 0; i < n; i++) {
                Person a = population.get(i);
                XY pa = a.getPosition();
                for (int j = i + 1; j < n; j++) {
                    Person b = population.get(j);
                    XY pb = b.getPosition();
                    int dist = Math.abs(pa.getX() - pb.getX())
                             + Math.abs(pa.getY() - pb.getY());
                    if (dist <= scenario.getParameters().getInfectionRadius()) {
                        if (a.isInfectious() && a.isCoughing() && b.isBreathing()) {
                            b.infect();
                        }
                        if (b.isInfectious() && b.isCoughing() && a.isBreathing()) {
                            a.infect();
                        }
                    }
                }
            }

            if ((tick + 1) % k == 0) {
                takeSnapshot();
                SHARED_SNAPSHOTS[patchId] = ownSnapshot;

                try {
                    BARRIER.await();
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } catch (BrokenBarrierException be) {
                    throw new RuntimeException(be);
                }

                // merge your neighbours
                for (Patch nb : neighbours) {
                    synchronizeSnapshot(SHARED_SNAPSHOTS[nb.patchId]);
                }

                try {
                    BARRIER.await();
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } catch (BrokenBarrierException be) {
                    throw new RuntimeException(be);
                }

                pruneOutsidePadding();
            }

            saveTraceEntry();
            tick++;
        }
    }
}
