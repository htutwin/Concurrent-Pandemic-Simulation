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

import com.pseuco.cp25.model.InfectionState;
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
    public Map<String, List<Statistics>> localStatistics;

    public Patch(int patchId, int k, Rectangle realRect, Rectangle paddedRect, Scenario scenario, Validator validator) {
        this.patchId = patchId;
        this.k = k;
        this.realRect = realRect;
        this.paddedRect = paddedRect;
        this.scenario = scenario;
        this.validator = validator;
    }

    public void Setup(List<Person> population, List<Patch> neighbours) {
        this.population = population.stream().map(p -> p.clone(this)).collect(Collectors.toCollection(ArrayList::new));
        // for (var p : population) {
        //     if (p.getName().equals("Zombie4")) {
        //         System.out.printf("Patch %d initialized with [%s] with rngstate=%s\n", patchId, p.getName(), p.getInfo().getSeed());
        //     }
        // }

        this.neighbours = neighbours;
        traceEntries = new ArrayList<>();
        tick = 0;

        for (Patch neighbor : neighbours) {
            BlockingQueue<Snapshot> inbox = new ArrayBlockingQueue<>(1);
            inboxes.put(neighbor, inbox);
            neighbor.registerInboxFrom(this, inbox);  // Tell neighbor how to send to me
        }
        this.localStatistics = new HashMap<>();
        for (String key : scenario.getQueries().keySet()) {
            this.localStatistics.put(key, new ArrayList<>());
        }

        // Create zero trace
        saveTraceEntry();
    }

    public void registerInboxFrom(Patch sender, BlockingQueue<Snapshot> inbox) {
        outboxes.put(sender, inbox);
    }

    private void takeSnapshot() {
        ownSnapshot = new Snapshot(population.stream().filter(p -> realRect.contains(p.getPosition())).toList());
    }

    private void computeStatistics() {
        for (Map.Entry<String, Query> entry : scenario.getQueries().entrySet()) {
            String key = entry.getKey();
            Query query = entry.getValue();

            long susceptible = population.stream().filter(
                    p -> p.isSusceptible() && realRect.contains(p.getPosition()) &&
                        query.getArea().contains(p.getPosition())
            ).count();

            long infected = population.stream().filter(
                    p -> p.isInfected() && realRect.contains(p.getPosition()) &&
                        query.getArea().contains(p.getPosition())
            ).count();

            long infectious = population.stream().filter(
                    p -> p.isInfectious() && realRect.contains(p.getPosition()) &&
                        query.getArea().contains(p.getPosition())
            ).count();

            long recovered = population.stream().filter(
                    p -> p.isRecovered() && realRect.contains(p.getPosition()) &&
                        query.getArea().contains(p.getPosition())
            ).count();

            this.localStatistics.get(key).add(new Statistics(susceptible, infected, infectious, recovered));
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
        population.removeIf(p -> !paddedRect.contains(p.getPosition()));
        for (var snapshot : neighborSnapshots.values()) {
            for (var person : snapshot.people) {
                if (paddedRect.contains(person.getPosition())) {
                    boolean doSync = true;
                    for (var ourPerson : population) {
                        if (ourPerson.getId() == person.getId()) {
                            // if (realRect.contains(ourPerson.getPosition())) {
                            //     doSync = false;
                            //     break;
                            // }
                            // if (!(ourPerson.getPosition().equals(person.getPosition()))) {
                            //     System.out.printf("OFFSYNC! tick=%d id=%d\n", tick, ourPerson.getId());
                            //     System.out.printf("Person A state: %s\n", ourPerson.getPosition());
                            //     System.out.printf("Person B state: %s\n", person.getPosition());
                            // }
                        }
                    }
                    if (doSync) {
                        // if (tick > 397 && tick < 401) {
                        //     for (var p : population) {
                        //         //&& p.getName().equals("Zombie4")
                        //         if (p.getId() == person.getId() && !p.getPosition().equals(person.getPosition()) && p.getName().equals("Jannis")) {
                        //             System.out.printf("Patch %d tick %d wants to replace %s with pos=%s with outside guy with pos=%s\n", patchId, tick, p.getName(), p.getPosition(), person.getPosition());
                        //         }
                        //     }
                        // }
                        population.removeIf(p -> p.getId() == person.getId());
                        population.add(person.clone(this));
                        // for (var p : population) {
                        //     if (p.getId() == person.getId()) {
                        //         System.out.printf("Patch %d tick %d wants to replace %s with pos=%s with outside guy with pos=%s [after]\n", patchId, tick, p.getName(), p.getPosition(), person.getPosition());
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
        Map<String, Integer> nameToIndex = new HashMap<>();
        var referenceList = scenario.getPopulation();
        for (int j = 0; j < referenceList.size(); j++) {
            nameToIndex.put(referenceList.get(j).getName(), j);
        }
        while (tick < scenario.getTicks()) {
            validator.onPatchTick(tick, patchId);
            
            // if (tick > 397 && tick < 402) {
            //     for (Person person : this.population) {
            //         if (person.getName().equals("Jannis")) {
            //             boolean isReal = realRect.contains(person.getPosition());
            //             System.out.printf("BEFORE %s Patch %d tick %d, Jannis at pos=%s %s\n", isReal ? "REAL" : "OUTSIDE", patchId, tick, person.getPosition(), toHex(person.getInfo().getSeed()));
            //         }
            //     }
            // }
            population.sort(Comparator.comparingInt(p -> nameToIndex.get(p.getName())));
            for (Person person : this.population) {
                // if this were a patch, the `onPersonTick` method should be called here
                validator.onPersonTick(tick, patchId, person.getId());
                person.tick();
            }

            // if (tick > 397 && tick < 402) {
            //     for (Person person : this.population) {
            //         if (person.getName().equals("Jannis")) {
            //             boolean isReal = realRect.contains(person.getPosition());
            //             System.out.printf("AFTER %s Patch %d tick %d, Jannis at pos=%s %s\n", isReal ? "REAL" : "OUTSIDE", patchId, tick, person.getPosition(), toHex(person.getInfo().getSeed()));
            //         }
            //     }
            // }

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
            
            if ((tick + 1) % k == 0) {
                // sync
                takeSnapshot();
                sendToNeighbors();
                Map<Patch, Snapshot> neighborSnapshots = waitForNeighborSnapshots();
                synchronize(neighborSnapshots);
            }

            saveTraceEntry();
            
            tick++;
        }
    }

    private void saveTraceEntry() {
        // Get info of people inside our actual region
        if (scenario.getTrace()) {
            List<PersonInfo> infos = population.stream()
                            .filter(p -> realRect.contains(p.getPosition()))
                            .map(Person::getInfo).toList();
            traceEntries.add(new TraceEntry(infos));
        }
        computeStatistics();
    }

    public static String toHex(byte[] bytes) {
        char[] hexArray = "0123456789abcdef".toCharArray();
        char[] hexChars = new char[bytes.length * 2];

        for (int j = 0; j < bytes.length; j++) {
            int v = bytes[j] & 0xFF; // Convert signed byte to unsigned int
            hexChars[j * 2] = hexArray[v >>> 4];      // High nibble
            hexChars[j * 2 + 1] = hexArray[v & 0x0F];  // Low nibble
        }

        return new String(hexChars);
    }
}
