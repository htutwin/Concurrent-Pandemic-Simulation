package com.pseuco.cp25.simulation.rocket;

import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Collectors;

import com.pseuco.cp25.model.*;
import com.pseuco.cp25.simulation.common.Context;
import com.pseuco.cp25.simulation.common.Person;
import com.pseuco.cp25.validator.Validator;

public class Patch implements Runnable, Context {
    public final class Snapshot {
        public final Person[] people;

        public Snapshot(List<Person> personList) {
            this.people = personList.stream().map(p -> p.clone(null)).toArray(Person[]::new);
        }
    }

    // attach countdown latch to snapshot
    public final class CountdownSnapshot {
        public final Snapshot snapshot;
        public final CountDownLatch ackLatch;

        public CountdownSnapshot(Snapshot snapshot, CountDownLatch ackLatch) {
            this.snapshot = snapshot;
            this.ackLatch = ackLatch;
        }
    }
    public final int patchId;

    public final Rectangle realRect;
    public final Rectangle paddedRect;
    private final int k;

    private final Scenario scenario;
    private final Validator validator;

    private List<Person> population;

    public final Map<Patch, BlockingQueue<CountdownSnapshot>> incoming  = new ConcurrentHashMap<>();
    public final Map<Patch, BlockingQueue<CountdownSnapshot>> outgoing  = new ConcurrentHashMap<>();

    private int tick = 0;

    public final List<TraceEntry> traceEntries = new ArrayList<>();
    public final Map<String, List<Statistics>> localStatistics = new HashMap<>();

    public Patch(int patchId, int k, Rectangle realRect, Rectangle paddedRect, Scenario scenario, Validator validator) {
        this.patchId = patchId;
        this.k = k;
        this.realRect = realRect;
        this.paddedRect = paddedRect;
        this.scenario   = scenario;
        this.validator  = validator;

        for (String key : scenario.getQueries().keySet()) {
            localStatistics.put(key, new ArrayList<>());
        }
    }


    public void setup(List<Person> allPeople, List<Patch> inNeighbors) {
        this.population = allPeople.stream()
            .filter(p -> paddedRect.contains(p.getPosition()))
            .map(p -> p.clone(this))
            .collect(Collectors.toList());

        for (Patch src : inNeighbors) {
            BlockingQueue<CountdownSnapshot> q = new ArrayBlockingQueue<>(1);
            incoming.put(src, q); // so we create one queue for each incoming neighbour (e.g. we care about them)
            src.outgoing.put(this, q); // so we give them the same reference so they can put data in
        }

        // record tick 0
        saveTraceEntry();
    }

    private void syncPhase() {
        population.removeIf(p -> !paddedRect.contains(p.getPosition()));

        CountDownLatch outgoingLatch = new CountDownLatch(outgoing.size());

        for (var out : outgoing.entrySet()) {
            try {
                var outgoingOverlapOurs = out.getKey().paddedRect.intersect(realRect);
                Snapshot snap = new Snapshot(
                    population.stream()
                            .filter(p -> outgoingOverlapOurs.contains(p.getPosition()))
                            .collect(Collectors.toList())
                );
                CountdownSnapshot countdownSnap = new CountdownSnapshot(snap, outgoingLatch);
                out.getValue().put(countdownSnap);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        
        for (var in : incoming.values()) {
            try {
                CountdownSnapshot inSnap = in.take();
                applySnapshot(inSnap.snapshot);
                inSnap.ackLatch.countDown();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }

        // now we wait until everyone has actually received data
        try {
            outgoingLatch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
    }

    private void applySnapshot(Snapshot snap) {
        for (Person p : snap.people) {
            // if (paddedRect.contains(p.getPosition())) {
            population.removeIf(x -> x.getId() == p.getId());
            population.add(p.clone(this));
            // }
        }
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
            // System.out.printf("Patch %d simulating tick %d.\n", patchId, tick);
            validator.onPatchTick(tick, patchId);

            population.sort(Comparator.comparingInt(p -> nameToIdx.get(p.getName())));
            for (Person p : population) {
                validator.onPersonTick(tick, patchId, p.getId());
                p.tick();
            }
            population.forEach(Person::bustGhost);
            // population.removeIf(p -> !paddedRect.contains(p.getPosition()));

            for (int i = 0; i < population.size(); i++) {
                for (int j = i+1; j < population.size(); j++) {
                    Person a = population.get(i), b = population.get(j);
                    int dx = Math.abs(a.getPosition().getX() - b.getPosition().getX());
                    int dy = Math.abs(a.getPosition().getY() - b.getPosition().getY());
                    if (dx+dy <= scenario.getParameters().getInfectionRadius()) {
                        if (a.isInfectious() && a.isCoughing() && b.isBreathing()) b.infect();
                        if (b.isInfectious() && b.isCoughing() && a.isBreathing()) a.infect();
                    }
                }
            }

            if ((tick+1) % k == 0) syncPhase();

            saveTraceEntry();
            tick++;
        }
    }

    private void saveTraceEntry() {
        if (scenario.getTrace()) {
            List<PersonInfo> infos = population.stream()
                .filter(p -> realRect.contains(p.getPosition()))
                .map(Person::getInfo)
                .collect(Collectors.toList());
            traceEntries.add(new TraceEntry(infos));
        }

        var inside = population.stream()
            .filter(p -> realRect.contains(p.getPosition()))
            .toList();
        
        // for (var p : inside) {
        //     if (p.getName().equals("Minion #0001")) {
        //         System.out.printf("Minion1 is in patch %d at tick %d\n", patchId, tick);
        //     }
        // }

        for (var e : scenario.getQueries().entrySet()) {
            String key = e.getKey();
            Rectangle area = e.getValue().getArea();
            long s = inside.stream().filter(p -> p.isSusceptible() && area.contains(p.getPosition())).count();
            long i = inside.stream().filter(p -> p.isInfected()    && area.contains(p.getPosition())).count();
            long x = inside.stream().filter(p -> p.isInfectious()  && area.contains(p.getPosition())).count();
            long r = inside.stream().filter(p -> p.isRecovered()   && area.contains(p.getPosition())).count();
            localStatistics.get(key).add(new Statistics(s,i,x,r));
        }
    }
}
