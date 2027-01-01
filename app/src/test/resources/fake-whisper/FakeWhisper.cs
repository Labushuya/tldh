// Stands in for whisper-cli in engine tests on Windows. fake-whisper.sh does the same elsewhere.
using System; using System.IO; using System.Threading;
// Needed for paths over 260 characters: test folders contain the test's name.
[assembly: System.Runtime.Versioning.TargetFramework(".NETFramework,Version=v4.8")]
class FakeWhisper {
  static int Main(string[] args) {
    string dir = Path.GetDirectoryName(System.Diagnostics.Process.GetCurrentProcess().MainModule.FileName);
    // Windows cannot rename a folder that is some process's working directory; Android can.
    Directory.SetCurrentDirectory(dir);
    string mode = File.ReadAllText(Path.Combine(dir, "mode.txt")).Trim();
    string outBase = null;
    for (int i = 0; i < args.Length - 1; i++) if (args[i] == "-of") outBase = @"\\?\" + args[i + 1];
    File.AppendAllText(Path.Combine(dir, "runs.txt"), outBase + "\n");
    Console.Error.WriteLine("whisper_print_progress_callback: progress =  50%");
    Console.WriteLine("[00:00:00.000 --> 00:00:01.000]  Hallo Welt"); Console.Out.Flush();
    if (mode == "hold") for (int n = 0; n < 300 && !File.Exists(Path.Combine(dir, "release")); n++) Thread.Sleep(100);
    if (mode == "killed") return 137;
    if (mode == "no-output") return 0;
    File.WriteAllText(outBase + ".json", "{\"transcription\":[{\"offsets\":{\"from\":0,\"to\":1000},\"text\":\" Hallo Welt\",\"tokens\":[{\"text\":\" Hallo\",\"offsets\":{\"from\":0,\"to\":500},\"p\":0.9},{\"text\":\" Welt\",\"offsets\":{\"from\":500,\"to\":1000},\"p\":0.3}]}]}");
    File.WriteAllText(outBase + ".txt", "Hallo Welt");
    if (mode == "block-state") Directory.CreateDirectory(Path.Combine(Path.GetDirectoryName(outBase), "state.json.tmp"));
    return 0;
  }
}
