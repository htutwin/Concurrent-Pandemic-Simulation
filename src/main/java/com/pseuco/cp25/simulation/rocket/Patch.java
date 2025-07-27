package com.pseuco.cp25.simulation.rocket;

import java.util.*;
import java.util.stream.Collectors;

import com.pseuco.cp25.model.*;
import com.pseuco.cp25.simulation.common.Context;
import com.pseuco.cp25.simulation.common.Person;
import com.pseuco.cp25.simulation.common.Person.PersonIDComparator;
import com.pseuco.cp25.validator.Validator;

public class Patch implements Runnable, Context {
    // Patch info
    public final int patchId;
    private final Rectangle realRect;
    private final Rectangle paddedRect;
    private final int k;

    // Simulation info
    private final Scenario scenario;
    private final Validator validator;

    // Communication
    private final List<PatchChannel> outgoingChannels = new ArrayList<>();
    private final List<PatchChannel> incomingChannels = new ArrayList<>();
    
    // Simulation data
    private List<Person> population;
    private int tick = 0;

    // Statistics data
    private final List<TraceEntry> traceEntries = new ArrayList<>();
    private final Map<String, List<Statistics>> localStatistics = new HashMap<>();

    private static PersonIDComparator personComparator = new PersonIDComparator();     

    public Patch(int patchId, int k, Rectangle realRect, Rectangle paddedRect,
        Scenario scenario, Validator validator) {
        this.patchId = patchId;
        this.k = k;
        this.realRect = realRect;
        this.paddedRect = paddedRect;
        this.scenario = scenario;
        this.validator = validator;

        // Initialize statistics
        for (String key : scenario.getQueries().keySet()) {
            localStatistics.put(key, new ArrayList<>());
        }
    }

    /* Assign neighbours and people to patches after the patch is created */
    public void setup(List<Person> allPeople, List<Patch> neighbours) {
        // Only save people that are inside our patch padding
        this.population = allPeople.stream()
            .filter(p -> paddedRect.contains(p.getPosition()))
            .map(p -> p.clone(this))
            .collect(Collectors.toList());
        population.sort(personComparator);

        // Establish communication with all neighbours
        for (Patch toNeighbour : neighbours) {
            // Determine which part of OUR patch the neighbour cares about
            var neighbourOverlap = toNeighbour.getPaddedRect().intersect(realRect);
            // Create a channel that can be used to send data to that neighbour 
            var outgoingChannel = new PatchChannel(toNeighbour, neighbourOverlap);
            // Store the channel as outgoing for us and incoming for neighbour
            outgoingChannels.add(outgoingChannel);
            toNeighbour.addIncomingChannel(outgoingChannel);
        }

        // Record tick 0
        saveTraceEntry();
    }

    /* Register incoming communication channel from another patch */
    public void addIncomingChannel(PatchChannel channel) {
        incomingChannels.add(channel);
    }

    @Override
    public void run() {
        // Iterate until we reach last tick
        while (tick < scenario.getTicks()) {
            // Synchronize every K ticks
            if (tick != 0 && tick % k == 0) {
                try {
                    syncWithNeighbours();
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
            }

            // Run tick on each person
            validator.onPatchTick(tick, patchId);
            for (Person p : population) {
                validator.onPersonTick(tick, patchId, p.getId());
                p.tick();
            }

            population.forEach(Person::bustGhost);

            // Spread the infection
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
            
            // Save the trace for output and statistics
            saveTraceEntry();
            tick++;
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

    public List<TraceEntry> getTraceEntries() {
        return traceEntries;
    }

    public Map<String, List<Statistics>> getStatistics() {
        return localStatistics;
    }

    private void syncWithNeighbours() throws InterruptedException {
        // Remove anyone who is outside our actual patch (we will sync them now)
        population.removeIf(p -> !realRect.contains(p.getPosition()));

        // Send out copies of relevant people to all neighbours (via outgoing channels)
        for (var outChannel : outgoingChannels) {
            var toPatch = outChannel.getPatch();
            var patchRect = outChannel.getRect();
            var patchData = new ArrayList<Person>();
            
            // Filter people that are inside the neighbours padding overlap with our patch rect
            for (var p : population) {
                if (patchRect.contains(p.getPosition())) {
                    patchData.add(p.clone(toPatch));
                }
            }
            outChannel.put(patchData); // blocking
        }

        // Receive the people from all incoming channels and add them to our population
        for (var inChannel : incomingChannels) {
            var incomingPeople = inChannel.get(); // blocking
            population.addAll(incomingPeople);
        }

        // Sort people after so we process them in correct order
        population.sort(personComparator);
    }

    private void saveTraceEntry() {
        if (scenario.getTrace()) {
            // Store PersonInfo of people inside our patch for output
            List<PersonInfo> infos = new ArrayList<>(population.size() / 2);
            for (var p : population) {
                if (realRect.contains(p.getPosition())) {
                    infos.add(p.getInfo());
                }
            }
            traceEntries.add(new TraceEntry(infos));
        }
        
        // Find everyone inside our patch first (for statistics)
        List<Person> inside = new ArrayList<>(population.size() / 2);
        for (var p : population) {
            if (realRect.contains(p.getPosition())) {
                inside.add(p);
            }
        }
        
        // Then filter the inside list for relevant data and add to local statistics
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
