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
import com.pseuco.cp25.model.Rectangle;
import com.pseuco.cp25.model.Scenario;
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

        public Snapshot clone() {
            return new Snapshot(Arrays.asList(people));
        }
    }

    public final int patchId;

    public final Rectangle realRect;
    public final Rectangle paddedRect;
    private final int k;

    private final Scenario scenario;
    private final Validator validator;
    private ArrayList<Person> population; 
    private List<Patch> neighbours;
    private int tick;
    private final Map<Patch, BlockingQueue<Snapshot>> inboxes = new ConcurrentHashMap<>();
    private final Map<Patch, BlockingQueue<Snapshot>> outboxes = new ConcurrentHashMap<>();
    private Snapshot ownSnapshot;

    public List<TraceEntry> traceEntries;

    public Patch(int patchId, int k, Rectangle realRect, Rectangle paddedRect, Scenario scenario, Validator validator) {
        this.patchId = patchId;
        this.k = 1;
        this.realRect = realRect;
        this.paddedRect = paddedRect;
        this.scenario = scenario;
        this.validator = validator;
    }

    public void Setup(List<Person> population, List<Patch> neighbours) {
        this.population = population.stream().map(p -> p.clone(this)).collect(Collectors.toCollection(ArrayList::new));
        for (var p : population) {
            if (p.getName().equals("Zombie4")) {
                System.out.printf("Patch %d initialized with [%s] with rngstate=%s\n", patchId, p.getName(), p.getInfo().getSeed());
            }
        }

        this.neighbours = neighbours;
        traceEntries = new ArrayList<>();
        tick = 0;

        for (Patch neighbor : neighbours) {
            inboxes.put(neighbor, new ArrayBlockingQueue<>(1));
        }

        // Create zero trace
        SaveTraceEntry();
    }

    public void connectNeighbours() {
        for (Patch neighbour : neighbours) {
            this.outboxes.put(neighbour, neighbour.inboxes.get(this));
        }
    }

    private void takeSnapshot() {
        ownSnapshot = new Snapshot(population.stream().filter(p -> realRect.contains(p.getPosition())).toList());

        if (tick == 50) {
            for (var p : ownSnapshot.people) {
                if (p.getName().equals("Zombie4")) {
                        System.out.printf("Patch %d is sending [%s] with rngstate=%s\n", patchId, p.getName(), p.getInfo().getSeed());

                }
            }
        }
    }

    private void sendToNeighbors() {
        for (Map.Entry<Patch, BlockingQueue<Snapshot>> entry : outboxes.entrySet()) {
            try {
                entry.getValue().put(ownSnapshot); // blocks if queue is full
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private Map<Patch, Snapshot> waitForNeighborSnapshots() {
        Map<Patch, Snapshot> received = new HashMap<>();
        for (Patch neighbor : neighbours) {
            try {
                Snapshot snap = inboxes.get(neighbor).take(); // blocking wait
                received.put(neighbor, snap);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return received;
    }

    private void synchronize(Map<Patch, Snapshot> neighborSnapshots) {
        for (var snapshot : neighborSnapshots.values()) {
            for (var person : snapshot.people) {
                if (!realRect.contains(person.getPosition()) && paddedRect.contains(person.getPosition())) {
                    boolean doSync = true;
                    for (var ourPerson : population) {
                        if (ourPerson.getId() == person.getId()) {
                            if (realRect.contains(ourPerson.getPosition())) {
                                doSync = false;
                                break;
                            }
                            if (!(ourPerson.getState().equals(person.getState()))) {
                                System.out.printf("OFFSYNC! tick=%d id=%d\n", tick, ourPerson.getId());
                                System.out.printf("Person A state: %s\n", ourPerson.getInfo().getSeed());
                                System.out.printf("Person B state: %s\n", person.getInfo().getSeed());
                            }
                            // if (ourPerson.getPosition().getX() != person.getPosition().getX() || ourPerson.getPosition().getY() != person.getPosition().getY()) {
                                // System.out.printf("OFFSYNC! tick=%d id=%d, our_pos=%s, their_pos=%s\n", tick, ourPerson.getId(), ourPerson.getPosition(), person.getPosition());
                            // }
                        }
                    }
                    // if ()
                    // if (p.)
                    if (doSync) {
                        // List<PersonInfo> populationCopy = population.stream().map(p -> p.getInfo()).toList();
                        for (var p : population) {
                            if (p.getId() == person.getId() && p.getName().equals("Zombie4")) {
                                System.out.printf("Patch %d tick %d wants to replace %s with rngstate=%s with outside guy with rngstate=%s\n", patchId, tick, p.getName(), p.getInfo().getSeed(), person.getInfo().getSeed());
                            }
                        }
                        population.removeIf(p -> p.getId() == person.getId());
                        population.add(person.clone(this));
                        for (var p : population) {
                            if (p.getId() == person.getId() && p.getName().equals("Zombie4")) {
                                 System.out.printf("Patch %d wants to replace %s with rngstate=%s [after]\n", patchId, p.getName(), p.getInfo().getSeed());
                            }
                        }
                        // List<PersonInfo> newPopulation = population.stream().map(p -> p.getInfo()).toList();
                        // for (var previousInfo : populationCopy) {
                        //     if (previousInfo.)
                        //     int test = 0;
                        //     for (var currentInfo : newPopulation) {
                        //         if (previousInfo.getName().equals(currentInfo.getName())) {
                        //             test += 1;
                        //             if (!previousInfo.equals(currentInfo)) {
                        //                 System.out.printf("!!!!! name=%s seedA=%s, seedB=%s %d \n", previousInfo.getName(), previousInfo.getSeed(), currentInfo.getSeed(),test);
                        //             }
                        //         }
                        //     }
                        // }
                    }
                }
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
        while (tick < scenario.getTicks()) {
            if (tick == 0) {

            for (var p : population) {
                if (p.getName().equals("Zombie4")) {
                    System.out.printf("PRE TICK rngstate=%s\n", p.getInfo().getSeed());
                }
            }
        }
            validator.onPatchTick(tick, patchId);
            Map<String, Integer> nameToIndex = new HashMap<>();
            var referenceList = scenario.getPopulation();
            for (int j = 0; j < referenceList.size(); j++) {
                nameToIndex.put(referenceList.get(j).getName(), j);
            }

            population.sort(Comparator.comparingInt(p -> nameToIndex.get(p.getName())));
            for (Person person : this.population) {
                // if this were a patch, the `onPersonTick` method should be called here
                validator.onPersonTick(tick, patchId, person.getId());
                person.tick();
            }

            // bust the ghosts of all persons
            this.population.stream().forEach(Person::bustGhost);

            // now compute how the infection spreads between the population
            for (int i = 0; i < this.population.size(); i++) {
                for (int j = i + 1; j < this.population.size(); j++) {
                    final Person iPerson = this.population.get(i);
                    final Person jPerson = this.population.get(j);
                    final XY iPosition = iPerson.getPosition();
                    final XY jPosition = jPerson.getPosition();
                    final int deltaX = Math.abs(iPosition.getX() - jPosition.getX());
                    final int deltaY = Math.abs(iPosition.getY() - jPosition.getY());
                    final int distance = deltaX + deltaY;
                    if (distance <= this.scenario.getParameters().getInfectionRadius()) {
                        if (iPerson.isInfectious() && iPerson.isCoughing() && jPerson.isBreathing()) {
                            jPerson.infect();
                        }
                        if (jPerson.isInfectious() && jPerson.isCoughing() && iPerson.isBreathing()) {
                            iPerson.infect();
                        }
                    }
                }
            }
            
            if (tick == 0) {
                System.out.printf("Patch=%d reached tick 50\n", patchId);
                for (var p : population) {
                    if (p.getName().equals("Zombie4")) {
                        System.out.printf("POST TICK rngstate=%s\n", p.getInfo().getSeed());
                    }
                }
            }
            if (tick > -1 && tick < 2) {
                System.out.printf("Patch=%d started syncing on tick=%d\n", patchId, tick);
                
                // // Sync here
                takeSnapshot();
                sendToNeighbors();
                Map<Patch, Snapshot> neighborSnapshots = waitForNeighborSnapshots();
                synchronize(neighborSnapshots);
                System.out.printf("Patch=%d ended syncing on tick=%d\n", patchId, tick);
            }

            SaveTraceEntry();
            tick++;
        }
    }

    private void SaveTraceEntry() {
        // Get info of people inside our actual region
        List<PersonInfo> infos = population.stream()
                        .filter(p -> realRect.contains(p.getPosition()))
                        .map(Person::getInfo).toList();
        traceEntries.add(new TraceEntry(infos));
    }
}
