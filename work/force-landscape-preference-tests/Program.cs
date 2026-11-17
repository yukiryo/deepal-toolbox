using Deepal.Toolbox.Android.Modules;

var passed = 0;
var failed = 0;

void Check(string name, Action body)
{
    try
    {
        body();
        Console.WriteLine("PASS " + name);
        passed++;
    }
    catch (Exception error)
    {
        Console.WriteLine("FAIL " + name + ": " + error.Message);
        failed++;
    }
}

void Expect(bool value, string message)
{
    if (!value) throw new InvalidOperationException(message);
}

T ExpectThrown<T>(Action action, string message) where T : Exception
{
    try
    {
        action();
    }
    catch (T error)
    {
        return error;
    }

    throw new InvalidOperationException(message);
}

Check("defaults to false when no enabled preference was saved", () =>
{
    var store = new MutatingForceLandscapeStore(false);
    var preference = new ForceLandscapePreference(store);

    Expect(!preference.Value, "a missing preference did not default to false");
    Expect(store.ReadCalls == 1, "construction did not read the persisted value exactly once");
});

Check("initializes the confirmed value from a stored true preference", () =>
{
    var store = new MutatingForceLandscapeStore(true);
    var preference = new ForceLandscapePreference(store);

    Expect(preference.Value, "a stored true preference was not restored");
    Expect(store.ReadCalls == 1, "construction did not read the persisted value exactly once");
});

Check("successful save updates the confirmed value", () =>
{
    var store = new MutatingForceLandscapeStore(false);
    var preference = new ForceLandscapePreference(store);

    preference.Save(true);

    Expect(preference.Value, "a confirmed save did not update the value");
    Expect(store.Current, "the confirmed save was not written to the store");
    Expect(store.Writes.SequenceEqual([true]), "the save did not write the requested value");
});

Check("rejected false save throws and keeps the previously confirmed value", () =>
{
    var store = new MutatingForceLandscapeStore(false);
    var preference = new ForceLandscapePreference(store);
    preference.Save(true);
    store.RejectNextWrite();

    ExpectThrown<IOException>(() => preference.Save(false), "a rejected write did not throw IOException");

    Expect(preference.Value, "a rejected write replaced the confirmed value");
    Expect(!store.Current, "the fake did not mutate its stored value before rejecting the write");
    Expect(store.ReadCalls == 1, "save failure re-read the mutated store instead of retaining the confirmed value");
});

Check("throwing write exception keeps the previously confirmed value", () =>
{
    var store = new MutatingForceLandscapeStore(true);
    var preference = new ForceLandscapePreference(store);
    var failure = new IOException("simulated disk failure");
    store.ThrowNextWrite(failure);

    var thrown = ExpectThrown<IOException>(() => preference.Save(false), "a throwing write did not propagate");

    Expect(ReferenceEquals(thrown, failure), "the store exception was replaced");
    Expect(preference.Value, "a throwing write replaced the confirmed value");
    Expect(!store.Current, "the fake did not mutate its stored value before throwing");
    Expect(store.ReadCalls == 1, "write exception re-read the mutated store instead of retaining the confirmed value");
});

Check("successful retry after rejection updates the confirmed value", () =>
{
    var store = new MutatingForceLandscapeStore(false);
    var preference = new ForceLandscapePreference(store);
    store.RejectNextWrite();

    ExpectThrown<IOException>(() => preference.Save(true), "the rejected first save did not throw");
    Expect(!preference.Value, "the rejected first save changed the confirmed value");
    Expect(store.Current, "the fake did not mutate its stored value before rejecting the first save");

    preference.Save(true);

    Expect(preference.Value, "a successful retry did not update the confirmed value");
    Expect(store.Current, "a successful retry did not remain in the store");
    Expect(store.Writes.SequenceEqual([true, true]), "the retry did not write the requested value");
    Expect(store.ReadCalls == 1, "save attempts re-read the store instead of retaining confirmed state");
});

Console.WriteLine($"Force landscape preference: {passed}/{passed + failed} passed.");
Environment.ExitCode = failed == 0 ? 0 : 1;

sealed class MutatingForceLandscapeStore(bool initial) : IForceLandscapePreferenceStore
{
    private readonly Queue<WriteOutcome> outcomes = [];

    public bool Current { get; private set; } = initial;
    public int ReadCalls { get; private set; }
    public List<bool> Writes { get; } = [];

    public bool Read()
    {
        ReadCalls++;
        return Current;
    }

    public bool Write(bool enabled)
    {
        Writes.Add(enabled);
        Current = enabled;

        var outcome = outcomes.Count == 0 ? WriteOutcome.Success : outcomes.Dequeue();
        if (outcome.Exception is not null) throw outcome.Exception;
        return outcome.Succeeded;
    }

    public void RejectNextWrite() => outcomes.Enqueue(new(false, null));

    public void ThrowNextWrite(Exception error) => outcomes.Enqueue(new(false, error));

    private readonly record struct WriteOutcome(bool Succeeded, Exception? Exception)
    {
        public static WriteOutcome Success => new(true, null);
    }
}
