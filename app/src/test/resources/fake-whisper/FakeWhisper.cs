// Stands in for whisper-cli, tinyasr-cli and cohere-cli in engine tests on Windows. fake-whisper.sh does the same elsewhere.
using System; using System.IO; using System.Threading;
// Needed for paths over 260 characters: test folders contain the test's name.
[assembly: System.Runtime.Versioning.TargetFramework(".NETFramework,Version=v4.8")]
class FakeWhisper {
  static int Main(string[] args) {
    string program = System.Diagnostics.Process.GetCurrentProcess().MainModule.FileName;
    string dir = Path.GetDirectoryName(program);
    // Windows cannot rename a folder that is some process's working directory; Android can.
    Directory.SetCurrentDirectory(dir);
    string own = Path.Combine(dir, "cohere-mode.txt");
    bool cohere = Path.GetFileName(program).Contains("cohere");
    string mode = File.ReadAllText(cohere && File.Exists(own) ? own : Path.Combine(dir, "mode.txt")).Trim();
    string outBase = null, pcm = null;
    for (int i = 0; i < args.Length - 1; i++) {
      if (args[i] == "-of") outBase = @"\\?\" + args[i + 1];
      if (args[i] == "--pcm") pcm = args[i + 1];
    }
    if (pcm != null) return Lines(dir, cohere ? "cohere" : "tinyasr", mode, pcm);
    File.AppendAllText(Path.Combine(dir, "runs.txt"), outBase + "\n");
    Console.Error.WriteLine("whisper_print_progress_callback: progress =  50%");
    Console.WriteLine("[00:00:00.000 --> 00:00:01.000]  Hallo Welt"); Console.Out.Flush();
    if (mode == "hold") WaitForRelease(dir);
    if (mode == "killed") return 137;
    if (mode == "no-output") return 0;
    // whisper-cli ends like this when it understands nothing.
    if (mode == "empty") { File.WriteAllText(outBase + ".json", "{\"transcription\":[]}"); File.WriteAllText(outBase + ".txt", ""); return 0; }
    File.WriteAllText(outBase + ".json", "{\"transcription\":[{\"offsets\":{\"from\":0,\"to\":1000},\"text\":\" Hallo Welt\",\"tokens\":[{\"text\":\" Hallo\",\"offsets\":{\"from\":0,\"to\":500},\"p\":0.9},{\"text\":\" Welt\",\"offsets\":{\"from\":500,\"to\":1000},\"p\":0.3}]}]}");
    File.WriteAllText(outBase + ".txt", "Hallo Welt");
    if (mode == "block-state") Directory.CreateDirectory(Path.Combine(Path.GetDirectoryName(outBase), "state.json.tmp"));
    return 0;
  }
  // tinyasr-cli and cohere-cli: print the lines the test has prepared; "hold" waits after each one.
  static int Lines(string dir, string name, string mode, string pcm) {
    File.AppendAllText(Path.Combine(dir, "runs.txt"), name + " " + pcm + "\n");
    Stream stdout = Console.OpenStandardOutput();
    // The app's own test sentence is understood, unless a test says otherwise.
    string lines = name + (pcm.Contains("self-test") ? "-self-test.txt" : "-output.txt");
    foreach (string line in File.ReadAllLines(Path.Combine(dir, lines))) {
      byte[] bytes = new System.Text.UTF8Encoding(false).GetBytes(line + "\n");
      stdout.Write(bytes, 0, bytes.Length); stdout.Flush();
      if (mode == "hold") WaitForRelease(dir);
    }
    if (mode == "killed") return 137;
    if (mode == "crashed") return 139;
    File.WriteAllText(Path.Combine(dir, name + "-ended"), "ended");
    return 0;
  }
  static void WaitForRelease(string dir) {
    for (int n = 0; n < 300 && !File.Exists(Path.Combine(dir, "release")); n++) Thread.Sleep(100);
  }
}
