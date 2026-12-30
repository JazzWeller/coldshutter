"""Run with: python3 -m unittest test_watch_camera"""
import unittest
import watch_camera as w

# Laid out the way the kernel prints it: include/trace/events/f2fs.h and ext4.h, with thread and process ids.
TRACE = """capturing trace... done
TRACE:
# tracer: nop
#
#           TASK-PID     TGID     CPU#  |||||  TIMESTAMP  FUNCTION
     kworker/u16:3-412   (  412) [002] .....  90.100000: block_bio_queue: 254,56 WS 1234 + 8 [kworker/u16:3]
 provider@2.7-se-1201    (  987) [004] .....  90.200000: f2fs_write_end: dev = (254,56), ino = 3221, pos = 0, len = 4096, copied = 4096
 provider@2.7-se-1202    (  987) [004] .....  90.200100: f2fs_write_end: dev = (254,56), ino = 3221, pos = 4096, len = 4096, copied = 100
 provider@2.7-se-1202    (  987) [004] .....  90.200200: ext4_da_write_end: dev 259,7 ino 15 pos 0 len 12 copied 12
           <...>-5000    (-----) [001] .....  90.300000: f2fs_write_end: dev = (254,56), ino = 77, pos = 0, len = 10, copied = 10
 pool-2-thread-1-7001    ( 7000) [005] .....  90.400000: f2fs_write_end: dev = (254,56), ino = 90, pos = 0, len = 4096, copied = 3000000
"""
PS = "  PID NAME\n  987 android.hardware.camera.provider@2.7-service-google\n 7000 app.coldshutter\n 5000 logd\n 1100 cameraserver\n"


class Test(unittest.TestCase):
    def test_adds_up_writes_by_process(self):
        writes = w.parse(TRACE)
        self.assertEqual({987: 4208, 5000: 10, 7000: 3_000_000}, {pid: size for pid, (size, _) in writes.items()})
        self.assertEqual(2, len(writes[987][1]))

    def test_points_out_the_camera_process_and_not_us(self):
        text = w.report(w.parse(TRACE), w.parse_names(PS))
        self.assertIn(">       4 KB     2 files  android.hardware.camera.provider", text)
        self.assertIn("Camera processes (marked >) wrote 4 KB", text)
        self.assertNotIn("> " + "    3.0 MB", text)

    def test_says_so_when_the_camera_wrote_nothing_or_was_not_running(self):
        quiet = "\n".join(line for line in TRACE.splitlines() if "provider" not in line)
        self.assertIn("Camera processes wrote nothing.", w.report(w.parse(quiet), w.parse_names(PS)))
        self.assertIn("No camera process was running", w.report({}, {7000: "app.coldshutter"}))


if __name__ == "__main__":
    unittest.main()
