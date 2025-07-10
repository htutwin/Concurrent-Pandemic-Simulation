package com.pseuco.cp25.simulation.rocket;

import com.pseuco.cp25.model.Direction;
import com.pseuco.cp25.model.Output;
import com.pseuco.cp25.model.Partition;
import com.pseuco.cp25.model.Parameters;
import com.pseuco.cp25.model.PersonInfo;
import com.pseuco.cp25.model.Rectangle;
import com.pseuco.cp25.model.Scenario;
import com.pseuco.cp25.model.TraceEntry;
import com.pseuco.cp25.model.XY;
import com.pseuco.cp25.simulation.common.Context;
import com.pseuco.cp25.simulation.common.Person;
import com.pseuco.cp25.simulation.common.Simulation;
import com.pseuco.cp25.validator.InsufficientPaddingException;
import com.pseuco.cp25.validator.Validator;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import javax.swing.border.Border;

/**
 * Your implementation shall go into this class.
 *
 * <p>
 * This class has to implement the <em>Simulation</em> interface.
 * </p>
 */
public class Rocket implements Simulation {
    public enum Direction {
        TOP(0, -1), BOTTOM(0, 1), LEFT(-1, 0), RIGHT(1, 0),
        TOP_LEFT(-1, -1), TOP_RIGHT(1, -1), BOTTOM_LEFT(-1, 1), BOTTOM_RIGHT(1, 1);

        private final int dx, dy;

        Direction(int dx, int dy) {
            this.dx = dx;
            this.dy = dy;
        }

        public int dx() {
            return dx;
        }

        public int dy() {
            return dy;
        }

        public static Direction opposite(Direction dir) {
            for (Direction d : values()) {
                if (d.dx == -dir.dx && d.dy == -dir.dy)
                    return d;
            }
            return null;
        }
    }

    public class BorderSnapshot {
        private final List<Person> borderPeople;

        public BorderSnapshot(List<Person> people) {
            this.borderPeople = List.copyOf(people);
        }

        public List<Person> getBorderPeople() {
            return borderPeople;
        }
    }

    public class PatchContext {
        private final List<Patch> neighbors;
        private final List<Person> initialAgents;
        private final Parameters parameters;
        private final boolean trace;
        private final Rectangle grid;
        private final List<Rectangle> obstacles;

        public PatchContext(List<Patch> neighbors, List<Person> agents, Parameters parameters,
                boolean trace, Rectangle grid, List<Rectangle> obstacles) {
            this.neighbors = neighbors;
            this.initialAgents = agents;
            this.parameters = parameters;
            this.trace = trace;
            this.grid = grid;
            this.obstacles = obstacles;
        }

        public List<Patch> getNeighbors() {
            return neighbors;
        }

        public List<Person> getInitialAgents() {
            return initialAgents;
        }

        public Parameters getParameters() {
            return parameters;
        }

        public boolean isTraceEnabled() {
            return trace;
        }

        public Rectangle getGrid() {
            return grid;
        }

        public List<Rectangle> getObstacles() {
            return obstacles;
        }
    }

    public class Patch implements Runnable, Context {
        private final int patchId;
        private PatchContext context;
        private final Rectangle realRegion;
        private final Rectangle paddedRegion;
        private final Validator validator;
        private final int k, totalTicks;
        private final int padding;

        private List<Person> localAgents = new ArrayList<>();
        private final List<TraceEntry> traceEntries = new ArrayList<>();
        private final AtomicInteger currentTick = new AtomicInteger(0);

        private BorderSnapshot outgoingSnapshot = null;

        public Patch(int patchId, int k, int totalTicks, Validator validator,
                Rectangle realRegion, Rectangle paddedRegion, int padding, Parameters parameters) {
            this.patchId = patchId;
            this.k = k;
            this.totalTicks = totalTicks;
            this.validator = validator;
            this.realRegion = realRegion;
            this.paddedRegion = paddedRegion;
            this.padding = padding;
        }

        public void setContext(PatchContext context) {
            this.context = context;
            this.localAgents.addAll(context.getInitialAgents().stream().map(p -> p.clone(this)).toList());
        }

        public AtomicInteger getTickCounter() {
            return currentTick;
        }

        public Rectangle getRegion() {
            return realRegion;
        }

        public Rectangle getPaddedRegion() {
            return paddedRegion;
        }

        public List<Person> getLocalAgents() {
            return localAgents;
        }

        public List<TraceEntry> getTraceEntries() {
            return traceEntries;
        }

        public BorderSnapshot GetOutgoingSnapshot() {
            return outgoingSnapshot;
        }

        public TraceEntry getTraceEntryAt(int tick) {
            return tick < traceEntries.size() ? traceEntries.get(tick) : null;
        }

        @Override
        public void run() {
            int tick = 0;
            saveTrace();
            while (tick < totalTicks) {
                simulateTick(tick);
                saveTrace();
                // tick = currentTick.incrementAndGet();
                if ((tick + 1) % k == 0) {
                    publishSnapshot(tick);
                    tick = currentTick.incrementAndGet();
                    waitForNeighborTicks(tick);
                    consolidateBorderAgents();
                    // if (tick > 68 && tick < 72) {
                    //     System.out.printf("Tick %s for patch %s\n", tick, patchId);
                    //     for (Person p : localAgents) {
                    //         System.out.printf("%s %s %s\n", p.getName(), p.getPosition().getX(), p.getPosition().getY());
                    //     }
                    // }
                    // System.out.printf("Synchronizing patch %s at tick %s %s\n", patchId, tick, localAgents.size());
                } else {
                    tick = currentTick.incrementAndGet();
                }
            }
        }

        private void saveTrace() {
            if (context.isTraceEnabled()) {
                List<PersonInfo> infos = localAgents.stream().filter(p -> realRegion.contains(p.getPosition()))
                        .map(Person::getInfo).toList();
                traceEntries.add(new TraceEntry(infos));
            }
        }

        private void simulateTick(int tick) {
            validator.onPatchTick(tick, patchId);
            for (Person person : localAgents) {
                validator.onPersonTick(tick, patchId, person.getId());
                person.tick();
            }
            for (Person p : localAgents)
                p.bustGhost();

            int radius = context.getParameters().getInfectionRadius();

            for (int i = 0; i < localAgents.size(); i++) {
                for (int j = i + 1; j < localAgents.size(); j++) {
                    final Person pi = localAgents.get(i), pj = localAgents.get(j);
                    int dx = Math.abs(pi.getPosition().getX() - pj.getPosition().getX());
                    int dy = Math.abs(pi.getPosition().getY() - pj.getPosition().getY());
                    if (dx + dy <= radius) {
                        if (pi.isInfectious() && pi.isCoughing() && pj.isBreathing())
                            pj.infect();
                        if (pj.isInfectious() && pj.isCoughing() && pi.isBreathing())
                            pi.infect();
                    }
                }
            }
        }

        private void publishSnapshot(int tick) {
            List<Person> borderPeople = localAgents.stream()
                    .filter(p -> realRegion.contains(p.getPosition()))
                    .map(p -> p.clone(this))
                    .toList();
            BorderSnapshot snapshot = new BorderSnapshot(borderPeople);
            outgoingSnapshot = snapshot;
        }

        private void waitForNeighborTicks(int tick) {
            for (Patch n : context.getNeighbors()) {
                while (n.getTickCounter().get() < tick)
                    Thread.yield();
            }
        }

        private void consolidateBorderAgents() {
           for (Patch n : context.getNeighbors()) {
                for (Person incoming : n.GetOutgoingSnapshot().getBorderPeople()) {
                    if (!realRegion.contains(incoming.getPosition()) && paddedRegion.contains(incoming.getPosition())) {
                        localAgents.removeIf(p -> p.getId() == incoming.getId());
                        localAgents.add(incoming.clone(this));
                    }
                }
            }
        }

        // context stuff
        public Rectangle getGrid() {
            return context.getGrid();
        }

        public List<Rectangle> getObstacles() {
            return context.getObstacles();
        }

        public List<Person> getPopulation() {
            return localAgents;
        }
    }

    private final Scenario scenario;
    private final int padding, k;
    private final List<Patch> patches = new ArrayList<>();
    private final Map<Integer, Patch> patchById = new HashMap<>();
    private List<TraceEntry> trace = new ArrayList<>();

    public Rocket(Scenario scenario, int padding, Validator validator) throws InsufficientPaddingException {
        this.scenario = scenario;
        int r = scenario.getParameters().getInfectionRadius();
        int incubation = scenario.getParameters().getIncubationTime();
        this.k = calculateMaxK(padding, r, incubation);
        // System.out.println(k);
        this.padding = padding;

        Partition partition = scenario.getPartition();
        List<Integer> xCuts = new ArrayList<>(partition.getX());
        List<Integer> yCuts = new ArrayList<>(partition.getY());

        xCuts.add(0, 0);
        xCuts.add(scenario.getGrid().getSize().getX());
        yCuts.add(0, 0);
        yCuts.add(scenario.getGrid().getSize().getY());

        int width = xCuts.size() - 1;
        int height = yCuts.size() - 1;

        int patchId = 0;
        Map<XY, Patch> gridToPatch = new HashMap<>();
        Map<XY, List<Person>> patchPeople = new HashMap<>();

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                XY coord = new XY(x, y);
                patchPeople.put(coord, new ArrayList<>());
            }
        }

        // add people
        int id = 0;
        for (PersonInfo info : scenario.getPopulation()) {
            Person person = new Person(id++, null, scenario.getParameters(), info);
            XY pos = person.getPosition();

            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int x1 = xCuts.get(x), x2 = xCuts.get(x + 1);
                    int y1 = yCuts.get(y), y2 = yCuts.get(y + 1);

                    int px1 = Math.max(0, x1 - padding);
                    int py1 = Math.max(0, y1 - padding);
                    int px2 = Math.min(scenario.getGrid().getSize().getX(), x2 + padding);
                    int py2 = Math.min(scenario.getGrid().getSize().getY(), y2 + padding);

                    Rectangle paddedRect = new Rectangle(new XY(px1, py1), new XY(px2 - px1, py2 - py1));
                    // Rectangle test = new Rectangle(new XY(x1, y1), new XY(x2 - x1, y2 - y1));

                    if (paddedRect.contains(pos)) {
                        patchPeople.get(new XY(x, y)).add(person);
                    }
                }
            }
        }

        // actual patches
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                XY coord = new XY(x, y);
                int x1 = xCuts.get(x), x2 = xCuts.get(x + 1);
                int y1 = yCuts.get(y), y2 = yCuts.get(y + 1);

                Rectangle real = new Rectangle(new XY(x1, y1), new XY(x2 - x1, y2 - y1));
                int px1 = Math.max(0, x1 - padding);
                int py1 = Math.max(0, y1 - padding);
                int px2 = Math.min(scenario.getGrid().getSize().getX(), x2 + padding);
                int py2 = Math.min(scenario.getGrid().getSize().getY(), y2 + padding);

                Rectangle paddedRect = new Rectangle(new XY(px1, py1), new XY(px2 - px1, py2 - py1));
                Patch patch = new Patch(patchId, k, scenario.getTicks(), validator, real, paddedRect, padding,
                        scenario.getParameters());

                patchById.put(patchId, patch);
                gridToPatch.put(coord, patch);
                patchId++;
            }
        }

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                XY coord = new XY(x, y);
                Patch patch = gridToPatch.get(coord);
                Rectangle paddedRegion = patch.getPaddedRegion();
                List<Patch> neighbours = new ArrayList<>();
                for (Patch otherPatch : patchById.values()) {
                    if (paddedRegion.overlaps(otherPatch.getRegion())) {
                        neighbours.add(otherPatch);
                    }
                }

                List<Person> people = patchPeople.get(coord);
                PatchContext context = new PatchContext(
                        neighbours,
                        people,
                        scenario.getParameters(),
                        scenario.getTrace(),
                        scenario.getGrid(),
                        scenario.getObstacles()
                );

                patch.setContext(context);
                patches.add(patch);
            }
        }
    }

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
        if (scenario.getTrace())
            trace = mergeTracesFromPatches();
    }

    @Override
    public Output getOutput() {
        return new Output(scenario, trace, new HashMap<>());
    }

    private List<TraceEntry> mergeTracesFromPatches() {
        // should work
        List<TraceEntry> merged = new ArrayList<>();
        for (int tick = 0; tick < scenario.getTicks() + 1; tick++) {
            List<PersonInfo> people = new ArrayList<>();
            for (Patch p : patches) {
                TraceEntry e = p.getTraceEntryAt(tick);
                if (e != null)
                    people.addAll(e.getPopulation());
            }
            Map<String, Integer> nameToIndex = new HashMap<>();
            var referenceList = scenario.getPopulation();
            for (int i = 0; i < referenceList.size(); i++) {
                nameToIndex.put(referenceList.get(i).getName(), i);
            }

            people.sort(Comparator.comparingInt(p -> nameToIndex.get(p.getName())));
            merged.add(new TraceEntry(people));

            // System.out.printf("Population at tick %s is %s\n", tick, people.size());
        }
        // System.out.println(merged.size());
        return merged;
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