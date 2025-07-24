package com.pseuco.cp25.simulation.rocket;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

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
    public final class Snapshot {
        public final Person[] people;
        
        public Snapshot(List<Person> personList) {
            this.people = personList.stream().map(p -> p.clone(null)).toArray(Person[]::new);
        }
    }

    public final int patchId;
    public final Rectangle realRect, paddedRect;
    private final int k;
    private final Scenario scenario;
    private final Validator validator;

    private List<Person> population;

    private final List<Patch> neighbours = new ArrayList<>();
    private final List<Patch> outgoing = new ArrayList<>();

    private final Map<Patch, BlockingQueue<Snapshot>> inboxes = new ConcurrentHashMap<>();
    private final Map<Patch, BlockingQueue<Snapshot>> outboxes = new ConcurrentHashMap<>();

    private int tick = 0;
    public final List<TraceEntry> traceEntries = new ArrayList<>();
    public final Map<String,List<Statistics>> localStatistics = new HashMap<>();

    public Patch(int patchId, int k, Rectangle realRect, Rectangle paddedRect, Scenario scenario, Validator validator) {
        this.patchId    = patchId;
        this.k          = k;
        this.realRect   = realRect;
        this.paddedRect = paddedRect;
        this.scenario   = scenario;
        this.validator  = validator;

        for (String key : scenario.getQueries().keySet()) {
            localStatistics.put(key, new ArrayList<>());
        }
    }

    public void Setup(List<Person> allPeople, List<Patch> inNeighbors) {
        this.population = allPeople.stream()
            .filter(p -> paddedRect.contains(p.getPosition()))
            .map(p -> p.clone(this))
            .collect(Collectors.toList());

        this.neighbours.addAll(inNeighbors);
        for (Patch src : neighbours) {
            BlockingQueue<Snapshot> q = new ArrayBlockingQueue<>(1);
            inboxes.put(src, q);
            src.provideInboxFor(this, q);
        }

        // record tick 0
        saveTraceEntry();
    }

    private void provideInboxFor(Patch sender, BlockingQueue<Snapshot> queue) {
        this.outgoing.add(sender);
        this.outboxes.put(sender, queue);
    }

    private void syncPhase() {
        Snapshot snap = new Snapshot(
            population.stream()
                      .filter(p -> realRect.contains(p.getPosition()))
                      .collect(Collectors.toList())
        );

        for (Patch nbr : outgoing) {
            try {
                outboxes.get(nbr).put(snap);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }

        for (Patch nbr : neighbours) {
            try {
                Snapshot in = inboxes.get(nbr).take();
                synchronizeSnapshot(in);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }

        population.removeIf(p -> !paddedRect.contains(p.getPosition()));
    }

    private void synchronizeSnapshot(Snapshot snapshot) {
        for (Person p : snapshot.people) {
            if (paddedRect.contains(p.getPosition())) {
                population.removeIf(x -> x.getId() == p.getId());
                population.add(p.clone(this));
            }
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
            validator.onPatchTick(tick, patchId);

            population.sort(Comparator.comparingInt(p -> nameToIdx.get(p.getName())));
            for (Person p : population) {
                validator.onPersonTick(tick, patchId, p.getId());
                p.tick();
            }
            population.forEach(Person::bustGhost);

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

        for (var e : scenario.getQueries().entrySet()) {
            String key    = e.getKey();
            Rectangle area = e.getValue().getArea();
            long susceptible = inside.stream()
                        .filter(p -> p.isSusceptible() && area.contains(p.getPosition()))
                        .count();
            long infected = inside.stream()
                        .filter(p -> p.isInfected() && area.contains(p.getPosition()))
                        .count();
            long infectious = inside.stream()
                        .filter(p -> p.isInfectious() && area.contains(p.getPosition()))
                        .count();
            long recovered = inside.stream()
                        .filter(p -> p.isRecovered() && area.contains(p.getPosition()))
                        .count();
            localStatistics.get(key).add(new Statistics(susceptible, infected, infectious, recovered));
        }
    }
}
