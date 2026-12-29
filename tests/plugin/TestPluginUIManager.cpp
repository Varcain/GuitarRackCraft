#include "plugin/PluginChain.h"
#include "plugin/PluginUIManager.h"
#include "x11/X11NativeDisplay.h"
#include "x11/X11Worker.h"
#include <gtest/gtest.h>
#include <map>

extern "C" int __android_log_print(int, const char*, const char*, ...) { return 0; }

namespace guitarrackcraft {
namespace {

// The real manager talks to these display and LV2 endpoints. Tasks stay
// queued until the test explicitly drains them, including across rack edits.
struct Display {
    std::function<void()> idle;
    LV2PluginUI::ParameterCallback write;
    LV2PluginUI::AtomCallback atom;
    std::string request;
    int events = 0, files = 0, idles = 0, cleanups = 0;
};
std::map<int, Display> displays;
std::vector<std::function<void()>> tasks;
std::function<void()> duringIdle;
std::function<void(int)> duringInstantiate;
std::function<void()> duringCleanup;
thread_local int runningDisplay = -1;

void drain() {
    for (auto& task : tasks) task();
    tasks.clear();
}

class Plugin : public IPlugin {
public:
    std::shared_ptr<std::promise<void>> destroyed;
    ~Plugin() override { if (destroyed) destroyed->set_value(); }
    float parameter = 0;
    int atoms = 0;
    void activate(float, uint32_t) override {}
    void deactivate() override {}
    void process(const float* const*, float* const*, uint32_t) override {}
    uint32_t getNumInputPorts() const override { return 1; }
    uint32_t getNumOutputPorts() const override { return 1; }
    void setParameter(uint32_t, float value) override { parameter = value; }
    float getParameter(uint32_t) const override { return parameter; }
    void injectAtom(const void*, uint32_t) override { ++atoms; }
    PluginInfo getInfo() const override {
        PluginInfo info;
        info.hasX11Ui = true;
        info.x11UiBinaryPath = "test.so";
        return info;
    }
};

class Routing : public testing::Test {
protected:
    PluginChain chain;
    PluginUIManager manager;

    void SetUp() override {
        displays.clear();
        tasks.clear();
        duringIdle = {};
        duringInstantiate = {};
        duringCleanup = {};
        manager.setChain(&chain);
    }

    Plugin* add(int display = -1, int position = -1) {
        auto plugin = std::make_unique<Plugin>();
        auto* instance = plugin.get();
        int slot = chain.addPlugin(std::move(plugin), position);
        if (display >= 0) EXPECT_TRUE(manager.createPluginUI(manager.beginCreatePluginUI(slot, display), display, 1));
        return instance;
    }
};

TEST_F(Routing, RemoveAppendReorderAndInsertWithoutAnEditor) {
    add(10); // TS9
    add(11); // Racktifier
    auto* impulse = add(12);
    ASSERT_TRUE(manager.removePlugin(1));
    auto* california = add();
    manager.setParameter(2, 4, .65f);
    EXPECT_FLOAT_EQ(california->parameter, .65f);
    EXPECT_TRUE(tasks.empty());
    EXPECT_FALSE(manager.hasUIForPlugin(2));
    EXPECT_TRUE(manager.hasUIForPlugin(1));

    manager.destroyPluginUIForDisplay(11);
    EXPECT_EQ(displays[11].cleanups, 1);
    ASSERT_TRUE(chain.reorderPlugins(2, 1));
    manager.setParameter(1, 4, .3f);
    EXPECT_FLOAT_EQ(california->parameter, .3f);
    EXPECT_TRUE(tasks.empty());
    EXPECT_FLOAT_EQ(impulse->parameter, 0);

    manager.setParameter(2, 4, .8f);
    add(-1, 0);
    drain();
    EXPECT_EQ(displays[12].events, 1);
    EXPECT_FLOAT_EQ(impulse->parameter, .8f);
    ASSERT_TRUE(manager.removePlugin(0));
    displays[12].write(4, .9f);
    displays[12].atom(0, 0, nullptr);
    EXPECT_FLOAT_EQ(impulse->parameter, .9f);
    EXPECT_EQ(impulse->atoms, 1);
    displays[12].request = "ir";
    PluginUIManager::FileRequest request;
    ASSERT_TRUE(manager.pollFileRequest(request));
    EXPECT_EQ(request.pluginIndex, 2);
    EXPECT_EQ(request.propertyUri, "ir");
}

TEST_F(Routing, DetachedAndReplacedEditorsCannotReceiveOrSendLateEvents) {
    add(10);
    auto old = displays[10];
    manager.setParameter(0, 4, .5f);
    manager.deliverFileToUI(0, "ir", "test.wav");
    ASSERT_EQ(tasks.size(), 2u);
    ASSERT_TRUE(manager.removePlugin(0));
    EXPECT_EQ(displays[10].cleanups, 0);
    displays[10].request = "pending";
    PluginUIManager::FileRequest request;
    EXPECT_FALSE(manager.pollFileRequest(request));
    manager.destroyPluginUIForDisplay(10);
    manager.destroyPluginUIForDisplay(10);
    EXPECT_EQ(displays[10].cleanups, 1);
    auto* replacement = add(10);
    old.write(4, 1);
    old.atom(0, 0, nullptr);
    old.idle();
    drain();
    EXPECT_EQ(displays[10].events, 0);
    EXPECT_EQ(displays[10].files, 0);
    EXPECT_EQ(displays[10].idles, 0);
    EXPECT_FLOAT_EQ(replacement->parameter, 0);
    EXPECT_EQ(replacement->atoms, 0);
    manager.setParameter(0, 4, .2f);
    drain();
    EXPECT_EQ(displays[10].events, 1);
}

TEST_F(Routing, RecreatingAnEditorInvalidatesItsOldCallbacksEvenOnTheSameDSP) {
    auto* plugin = add(10);
    auto old = displays[10];
    manager.deliverFileToUI(0, "ir", "old.wav");
    ASSERT_TRUE(manager.createPluginUI(manager.beginCreatePluginUI(0, 12), 12, 1));
    manager.destroyPluginUIForDisplay(10);
    EXPECT_EQ(displays[10].cleanups, 1);
    old.write(4, .7f);
    old.atom(0, 0, nullptr);
    EXPECT_FLOAT_EQ(plugin->parameter, 0);
    EXPECT_EQ(plugin->atoms, 0);

    manager.deliverFileToUI(0, "ir", "new.wav");
    add(13, 0);
    drain();
    EXPECT_EQ(displays[10].files, 0);
    EXPECT_EQ(displays[12].files, 1);
    EXPECT_EQ(displays[13].files, 0);
}

TEST_F(Routing, DelayedCreationFollowsTheOriginalInstanceAndRejectsRemoval) {
    add();
    auto* intended = add();
    auto* survivor = add(12);
    auto request = manager.beginCreatePluginUI(1, 11);
    ASSERT_TRUE(manager.removePlugin(0));
    ASSERT_TRUE(manager.createPluginUI(request, 11, 1));
    displays[11].write(4, .75f);
    EXPECT_FLOAT_EQ(intended->parameter, .75f);
    EXPECT_FLOAT_EQ(survivor->parameter, 0);
    EXPECT_EQ(displays[12].cleanups, 0);

    auto removed = manager.beginCreatePluginUI(0, 13);
    ASSERT_TRUE(manager.removePlugin(0));
    add(14, 0);
    EXPECT_FALSE(manager.createPluginUI(removed, 13, 1));
    EXPECT_EQ(displays[14].cleanups, 0);
    EXPECT_TRUE(manager.hasUIForPlugin(0));
    EXPECT_TRUE(manager.hasUIForPlugin(1));

    auto stale = manager.beginCreatePluginUI(0, 15);
    auto latest = manager.beginCreatePluginUI(1, 15);
    EXPECT_FALSE(manager.createPluginUI(stale, 15, 1));
    manager.destroyPluginUIForDisplay(15);
    EXPECT_FALSE(manager.createPluginUI(latest, 15, 1));
    EXPECT_EQ(displays[12].cleanups, 0);
}

TEST_F(Routing, OlderRequestOnAnotherDisplayCannotDisplaceLatestEditor) {
    auto* plugin = add();
    auto old = manager.beginCreatePluginUI(0, 10);
    auto latest = manager.beginCreatePluginUI(0, 12);
    ASSERT_TRUE(manager.createPluginUI(latest, 12, 1));
    EXPECT_FALSE(manager.createPluginUI(old, 10, 1));
    EXPECT_EQ(displays[12].cleanups, 0);
    displays[12].write(4, .4f);
    EXPECT_FLOAT_EQ(plugin->parameter, .4f);
}

TEST_F(Routing, CancellationBeforeStartupAllowsImmediateDisplayReuse) {
    add();
    auto stale = manager.beginCreatePluginUI(0, 10);
    manager.destroyPluginUIForDisplay(10);
    auto* replacement = add(10);
    EXPECT_FALSE(manager.createPluginUI(stale, 10, 1));
    EXPECT_EQ(displays[10].cleanups, 0);
    displays[10].write(4, .3f);
    EXPECT_FLOAT_EQ(replacement->parameter, .3f);
}

TEST_F(Routing, RunningCancellationDrainsCleanupBeforeDisplayReuse) {
    add();
    auto stale = manager.beginCreatePluginUI(0, 10);
    std::promise<void> entered, resume, tearingDown, cleanup, finish;
    duringInstantiate = [&](int) { entered.set_value(); resume.get_future().wait(); };
    duringCleanup = [&] { cleanup.set_value(); finish.get_future().wait(); };
    auto creating = std::async(std::launch::async, [&] {
        return manager.createPluginUI(stale, 10, 1);
    });
    entered.get_future().wait();
    auto teardown = std::async(std::launch::async, [&] {
        tearingDown.set_value();
        manager.destroyPluginUIForDisplay(10);
    });
    tearingDown.get_future().wait();
    EXPECT_EQ(teardown.wait_for(std::chrono::milliseconds(50)), std::future_status::timeout);
    resume.set_value();
    EXPECT_EQ(cleanup.get_future().wait_for(std::chrono::seconds(1)), std::future_status::ready);
    EXPECT_EQ(teardown.wait_for(std::chrono::milliseconds(10)), std::future_status::timeout);
    finish.set_value();
    teardown.get();
    EXPECT_FALSE(creating.get());
    EXPECT_EQ(displays[10].cleanups, 1);

    duringInstantiate = {};
    duringCleanup = {};
    auto* replacement = add(10);
    displays[10].write(4, .7f);
    EXPECT_FLOAT_EQ(replacement->parameter, .7f);
    EXPECT_TRUE(manager.hasUIForPlugin(1));
}

TEST_F(Routing, StalledInstantiationAllowsOtherEditsAndEditorCreation) {
    auto* intended = add();
    add();
    add();
    auto request = manager.beginCreatePluginUI(0, 10);
    std::promise<void> entered, resume;
    duringInstantiate = [&](int display) {
        if (display == 10) {
            entered.set_value();
            resume.get_future().wait();
        }
    };
    auto creating = std::async(std::launch::async, [&] {
        return manager.createPluginUI(request, 10, 1);
    });
    entered.get_future().wait();
    auto edits = std::async(std::launch::async, [&] {
        return manager.removePlugin(1) && chain.reorderPlugins(0, 1) &&
               manager.createPluginUI(manager.beginCreatePluginUI(0, 11), 11, 1);
    });
    EXPECT_EQ(edits.wait_for(std::chrono::seconds(1)), std::future_status::ready);
    resume.set_value();
    EXPECT_TRUE(edits.get());
    EXPECT_TRUE(creating.get());
    displays[10].write(4, .6f);
    EXPECT_FLOAT_EQ(intended->parameter, .6f);
}

TEST_F(Routing, RemovalWaitsOnlyForTheEditorsOwnDSP) {
    auto stalled = std::make_shared<std::promise<void>>();
    auto unrelated = std::make_shared<std::promise<void>>();
    add()->destroyed = stalled;
    add()->destroyed = unrelated;
    auto request = manager.beginCreatePluginUI(0, 10);
    std::promise<void> entered, resume;
    duringInstantiate = [&](int) { entered.set_value(); resume.get_future().wait(); };
    auto creating = std::async(std::launch::async, [&] {
        return manager.createPluginUI(request, 10, 1);
    });
    entered.get_future().wait();
    auto removing = std::async(std::launch::async, [&] { return manager.removePlugin(0); });
    auto other = std::async(std::launch::async, [&] { return manager.removePlugin(1); });
    auto freed = stalled->get_future();
    EXPECT_EQ(unrelated->get_future().wait_for(std::chrono::seconds(1)), std::future_status::ready);
    EXPECT_EQ(freed.wait_for(std::chrono::milliseconds(10)), std::future_status::timeout);
    resume.set_value();
    EXPECT_TRUE(creating.get());
    EXPECT_TRUE(other.get());
    EXPECT_TRUE(removing.get());
    EXPECT_EQ(freed.wait_for(std::chrono::seconds(1)), std::future_status::ready);
}

TEST_F(Routing, BusyIdleCannotDelayParameterWritesAcrossReorder) {
    auto* impulse = add(12);
    auto* california = add();
    std::promise<void> entered, resume;
    duringIdle = [&] { entered.set_value(); resume.get_future().wait(); };
    std::thread idle(displays[12].idle);
    entered.get_future().wait();
    auto write = std::async(std::launch::async, [&] { manager.setParameter(1, 4, .65f); });
    EXPECT_EQ(write.wait_for(std::chrono::seconds(1)), std::future_status::ready);
    EXPECT_TRUE(chain.reorderPlugins(1, 0));
    resume.set_value();
    idle.join();
    write.get();
    EXPECT_FLOAT_EQ(california->parameter, .65f);
    EXPECT_FLOAT_EQ(impulse->parameter, 0);
    EXPECT_TRUE(tasks.empty());
}

TEST_F(Routing, BusyIdleDoesNotBlockPollingOrConsumeTheRequest) {
    add(10);
    displays[10].request = "ir";
    std::promise<void> entered, resume;
    duringIdle = [&] { entered.set_value(); resume.get_future().wait(); };
    std::thread idle(displays[10].idle);
    entered.get_future().wait();
    PluginUIManager::FileRequest request;
    auto poll = std::async(std::launch::async, [&] { return manager.pollFileRequest(request); });
    EXPECT_EQ(poll.wait_for(std::chrono::seconds(1)), std::future_status::ready);
    resume.set_value();
    idle.join();
    EXPECT_FALSE(poll.get());
    ASSERT_TRUE(manager.pollFileRequest(request));
    EXPECT_EQ(request.propertyUri, "ir");
}
} // namespace

void withDisplaySetIdleCallback(int display, X11NativeDisplay::IdleCallback cb) {
    displays[display].idle = std::move(cb);
}
void withDisplayRequestFrame(int) {}
bool withDisplayPostTaskAndWait(int display, std::function<void()> task) {
    runningDisplay = display;
    task();
    runningDisplay = -1;
    return true;
}
void withDisplayPostTask(int display, std::function<void()> task) {
    tasks.push_back([display, task] { withDisplayPostTaskAndWait(display, task); });
}
X11Worker::X11Worker() = default;
X11Worker::~X11Worker() = default;
X11Worker& getX11Worker() { static X11Worker worker; return worker; }
void X11Worker::postAndWait(Task) { FAIL() << "Unexpected fallback"; }

LV2PluginUI::LV2PluginUI() = default;
LV2PluginUI::~LV2PluginUI() = default;
bool LV2PluginUI::instantiate(const std::string&, const std::string&, const std::string&,
                              int display, unsigned long, IPlugin* plugin, ParameterCallback cb,
                              const std::string&, const std::string&) {
    EXPECT_EQ(display, runningDisplay);
    if (duringInstantiate) duringInstantiate(display);
    plugin_ = plugin;
    auto& endpoint = displays[display];
    endpoint.write = std::move(cb);
    endpoint.atom = atomCb_;
    uiHandle_ = &endpoint;
    return true;
}
bool LV2PluginUI::isValid() const { return uiHandle_ != nullptr; }
void LV2PluginUI::triggerResize() {}
void LV2PluginUI::syncOutputPorts(std::shared_mutex*) {}
void LV2PluginUI::portEvent(uint32_t, float) {
    EXPECT_EQ(uiHandle_, &displays[runningDisplay]);
    ++displays[runningDisplay].events;
}
void LV2PluginUI::deliverFilePath(const std::string&, const std::string&) {
    ++displays[runningDisplay].files;
}
std::string LV2PluginUI::getPendingFileRequest() {
    return std::exchange(static_cast<Display*>(uiHandle_)->request, {});
}
int LV2PluginUI::idle() {
    ++static_cast<Display*>(uiHandle_)->idles;
    if (duringIdle) duringIdle();
    return 0;
}
bool LV2PluginUI::gracefulShutdown(int display, int) {
    EXPECT_EQ(display, runningDisplay);
    EXPECT_EQ(plugin_.load(), nullptr);
    return true;
}
void LV2PluginUI::cleanup() {
    if (duringCleanup) duringCleanup();
    EXPECT_EQ(uiHandle_, &displays[runningDisplay]);
    ++displays[runningDisplay].cleanups;
}
} // namespace guitarrackcraft
