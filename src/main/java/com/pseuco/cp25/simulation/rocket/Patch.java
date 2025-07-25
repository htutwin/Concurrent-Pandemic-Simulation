package com.pseuco.cp25.simulation.rocket;

import java.util.*;
import java.util.stream.Collectors;

import com.pseuco.cp25.model.*;
import com.pseuco.cp25.simulation.common.Context;
import com.pseuco.cp25.simulation.common.Person;
import com.pseuco.cp25.validator.Validator;

public class Patch implements Runnable, Context {
    public final int patchId;

    private final Rectangle realRect;
    private final Rectangle paddedRect;
    private final int k;

    private final Scenario scenario;
    private final Validator validator;

    private List<Person> population;

    public final List<PatchChannel> outgoingChannels = new ArrayList<>();
    public final List<PatchChannel> incomingChannels = new ArrayList<>();

    private int tick = 0;

    public final List<TraceEntry> traceEntries = new ArrayList<>();
    public final Map<String, List<Statistics>> localStatistics = new HashMap<>();

    public Patch(int patchId, int k, Rectangle realRect, Rectangle paddedRect, Scenario scenario, Validator validator) {
        this.patchId = patchId;
        this.k = k;
        this.realRect = realRect;
        this.paddedRect = paddedRect;
        this.scenario = scenario;
        this.validator = validator;

        for (String key : scenario.getQueries().keySet()) {
            localStatistics.put(key, new ArrayList<>());
        }
    }


    public void setup(List<Person> allPeople, List<Patch> neighbours) {
        this.population = allPeople.stream()
            .filter(p -> paddedRect.contains(p.getPosition()))
            .map(p -> p.clone(this))
            .collect(Collectors.toList());

        for (Patch toNeighbour : neighbours) {
            var neighbourOverlap = toNeighbour.getPaddedRect().intersect(realRect);
            var outgoingChannel = new PatchChannel(toNeighbour, neighbourOverlap);
            outgoingChannels.add(outgoingChannel);
            toNeighbour.incomingChannels.add(outgoingChannel);
        }

        // record tick 0
        saveTraceEntry();
    }

    private void syncPhase() throws InterruptedException {
        population.removeIf(p -> !realRect.contains(p.getPosition()));

        for (var outChannel : outgoingChannels) {
            var toPatch = outChannel.getPatch();
            var patchRect = outChannel.getRect();
            var patchData = new ArrayList<Person>();
            
            for (var p : population) {
                if (patchRect.contains(p.getPosition())) {
                    patchData.add(p.clone(toPatch));
                }
            }
            outChannel.put(patchData);
        }

        for (var inChannel : incomingChannels) {
            var incomingPeople = inChannel.get();
            population.addAll(incomingPeople);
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

    public Rectangle getRealRect() {
        return realRect;
    }

    public Rectangle getPaddedRect() {
        return paddedRect;
    }

    @Override
    public void run() {
        Map<String,Integer> nameToIdx = new HashMap<>();
        var refList = scenario.getPopulation();
        for (int i = 0; i < refList.size(); i++) {
            nameToIdx.put(refList.get(i).getName(), i);
        }

        while (tick < scenario.getTicks()) {
            if (tick != 0 && tick % k == 0) {
                try {
                    syncPhase();
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
            }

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
            saveTraceEntry();
            tick++;
        }
    }

    private void saveTraceEntry() {
        if (scenario.getTrace()) {
            List<PersonInfo> infos = new ArrayList<>(population.size() / 2);
            for (var p : population) {
                if (realRect.contains(p.getPosition())) {
                    infos.add(p.getInfo());
                }
            }
            traceEntries.add(new TraceEntry(infos));
        }
        
        List<Person> inside = new ArrayList<>(population.size() / 2);
        for (var p : population) {
            if (realRect.contains(p.getPosition())) {
                inside.add(p);
            }
        }
        
        for (var e : scenario.getQueries().entrySet()) {
            String key = e.getKey();
            Rectangle area = e.getValue().getArea();
            long s = inside.stream().filter(p -> p.isSusceptible() && area.contains(p.getPosition())).count();
            long i = inside.stream().filter(p -> p.isInfected() && area.contains(p.getPosition())).count();
            long x = inside.stream().filter(p -> p.isInfectious() && area.contains(p.getPosition())).count();
            long r = inside.stream().filter(p -> p.isRecovered() && area.contains(p.getPosition())).count();
            localStatistics.get(key).add(new Statistics(s,i,x,r));
        }
    }
}
