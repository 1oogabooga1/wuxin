#include <stdio.h>

/* This translation unit contains no reference implementation or expected result. */
int main(void) {
    int a[4];
    int n;
    if (scanf("%d", &n) != 1 || n < 1 || n > 4) {
        return 1;
    }
    for (int i = 0; i < n; ++i) {
        if (scanf("%d", &a[i]) != 1 || a[i] < -2 || a[i] > 2) {
            return 1;
        }
    }

    int result = maximum(a, n);
    return printf("value=%d\n", result) < 0 || fflush(stdout) != 0;
}
