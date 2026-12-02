# Graph Report - klyd-graph  (2026-12-02)

## Corpus Check
- cluster-only mode — file stats not available

## Summary
- 236 nodes · 520 edges · 12 communities (5 shown, 7 thin omitted)
- Extraction: 91% EXTRACTED · 9% INFERRED · 0% AMBIGUOUS · INFERRED: 48 edges (avg confidence: 0.85)
- Token cost: 0 input · 0 output

## Community Hubs (Navigation)
- Community 0
- Community 1
- Community 2
- Community 4
- Community 5
- Community 6
- Community 7
- Community 8

## God Nodes (most connected - your core abstractions)
1. `PlayerController` - 42 edges
2. `MainActivity` - 33 edges
3. `PlayerActivity` - 27 edges
4. `Track` - 25 edges
5. `ArtworkLoader` - 14 edges
6. `Listener` - 12 edges
7. `TrackAdapter` - 11 edges
8. `VH` - 7 edges
9. `SquareFrameLayout` - 6 edges
10. `MusicRepository` - 5 edges

## Surprising Connections (you probably didn't know these)
- `MainActivity` --implements--> `Listener`  [EXTRACTED]
  app/src/main/java/com/rivalafk/klyd/MainActivity.java → app/src/main/java/com/rivalafk/klyd/PlayerController.java
- `MainActivity` --references--> `Track`  [EXTRACTED]
  app/src/main/java/com/rivalafk/klyd/MainActivity.java → app/src/main/java/com/rivalafk/klyd/Track.java
- `MainActivity` --references--> `TrackAdapter`  [EXTRACTED]
  app/src/main/java/com/rivalafk/klyd/MainActivity.java → app/src/main/java/com/rivalafk/klyd/TrackAdapter.java
- `PlayerActivity` --references--> `PlayerController`  [EXTRACTED]
  app/src/main/java/com/rivalafk/klyd/PlayerActivity.java → app/src/main/java/com/rivalafk/klyd/PlayerController.java
- `PlayerActivity` --implements--> `Listener`  [EXTRACTED]
  app/src/main/java/com/rivalafk/klyd/PlayerActivity.java → app/src/main/java/com/rivalafk/klyd/PlayerController.java

## Import Cycles
- None detected.

## Communities (12 total, 7 thin omitted)

### Community 0 - "Community 0"
Cohesion: 0.07
Nodes (3): PlayerActivity, AnimatorListenerAdapter, SettingsActivity

### Community 4 - "Community 4"
Cohesion: 0.11
Nodes (4): MusicRepository, SquareFrameLayout, ViewUtils, ViewOutlineProvider

### Community 5 - "Community 5"
Cohesion: 0.17
Nodes (3): ArtworkLoader, Callback, Track

### Community 6 - "Community 6"
Cohesion: 0.18
Nodes (3): SeekBar.OnSeekBarChangeListener, SeekBar.OnSeekBarChangeListener, SeekBar.OnSeekBarChangeListener

### Community 7 - "Community 7"
Cohesion: 0.16
Nodes (4): TrackAdapter, OnPick, Row, VH

## Knowledge Gaps
- **7 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `PlayerController` connect `Community 1` to `Community 0`, `Community 2`, `Community 3`, `Community 4`, `Community 5`, `Community 7`, `Community 8`?**
  _High betweenness centrality (0.229) - this node is a cross-community bridge._
- **Should `Community 0` be split into smaller, more focused modules?**
  _Cohesion score 0.07399577167019028 - nodes in this community are weakly interconnected._
- **Why does `PlayerActivity` connect `Community 0` to `Community 1`, `Community 4`, `Community 5`, `Community 6`, `Community 8`?**
  _High betweenness centrality (0.188) - this node is a cross-community bridge._
- **Should `Community 1` be split into smaller, more focused modules?**
  _Cohesion score 0.13825757575757575 - nodes in this community are weakly interconnected._
- **Why does `MainActivity` connect `Community 2` to `Community 0`, `Community 8`, `Community 5`, `Community 7`?**
  _High betweenness centrality (0.179) - this node is a cross-community bridge._
- **Should `Community 3` be split into smaller, more focused modules?**
  _Cohesion score 0.07936507936507936 - nodes in this community are weakly interconnected._
- **Should `Community 4` be split into smaller, more focused modules?**
  _Cohesion score 0.10666666666666667 - nodes in this community are weakly interconnected._