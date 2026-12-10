import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '../api/client';

export const profileKeys = {
  me: () => ['profile'],
};

/** The signed-in user's profile; the preferences page and the editor-mode preference share this entry. */
export function useProfile({ enabled = true } = {}) {
  return useQuery({
    queryKey: profileKeys.me(),
    queryFn: () => api.getProfile(), // the api function takes no signal
    enabled,
  });
}

/** `mutate(data)`: writes the server's response into the profile cache. */
export function useUpdateProfile() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (data) => api.updateProfile(data),
    onSuccess: (updated) => queryClient.setQueryData(profileKeys.me(), updated),
  });
}

/** `mutate(confirmLoginName)`. */
export function useDeleteAccount() {
  return useMutation({ mutationFn: (confirmLoginName) => api.deleteAccount(confirmLoginName) });
}
