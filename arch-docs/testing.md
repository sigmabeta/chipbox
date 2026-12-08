# Testing

Beyond unit tests and Paparazzi screenshots, Chipbox has a **cross-platform UI
test framework** (`:cbox:common:uitest`). A test scripts the real Compose UI —
the actual `ChipboxAppUi` shell, real ViewModels, real navigation — over fake
data via a small DSL:

```kotlin
runChipboxUiTest {
    startAtScreen(GameDetail(firstGame().id))
    assertTitle("Metal Slug")
    clickWideItem(name = "JIM")
    assertNavigationEvent(ArtistDetail(3023))
    assertDirectorReceived(SessionRequest.Play)
}
```

The same specs run on two targets:

```sh
./gradlew :cbox:common:uitest:jvmTest                  # desktop JVM (headless, fast)
./gradlew :cbox:common:uitest:connectedAndroidDeviceTest   # on a connected device/emulator
```

To **watch** a run on a device, add `-Pchipbox.uitest.actionDelayMs=<ms>` — it inserts a real pause
before each click and before the test ends, so you can see each action's effect (omit or `0` for no
delay):

```sh
./gradlew :cbox:common:uitest:connectedAndroidDeviceTest -Pchipbox.uitest.actionDelayMs=1500
```

When a spec fails, the harness dumps a **screenshot** and a **semantics-tree
dump** of the live scene (named `<TestClass>.<method>.png` /
`<TestClass>.<method>-semantics.txt`) before rethrowing:

- **desktop** — `cbox/common/uitest/build/uitest-failures/`
- **on-device** — pulled back to
  `cbox/common/uitest/build/outputs/connected_android_test_additional_output/androidDeviceTest/connected/<device>/`

See [`architecture/ui-test-dsl.md`](architecture/ui-test-dsl.md) for the design (verbs, the Metro test
graph, and the source-set topology).
